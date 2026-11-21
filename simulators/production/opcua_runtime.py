"""정식 OPC UA 실행 경로. MQTT는 구독 전용이며 생산 코어는 async 루프 한 곳이 변경한다."""
import asyncio
import logging
import math
import queue
import threading
import time
from datetime import datetime, timedelta, timezone

from production.opcua_state import DEFAULT_ENDPOINT, OpcUaStateServer

log = logging.getLogger("production-opcua")


class MqttInput:
    def __init__(self, subscriptions, host, port, client_id="production-sim-opcua", client=None,
                 queue_size=4096):
        if client is None:
            import paho.mqtt.client as mqtt
            client = mqtt.Client(mqtt.CallbackAPIVersion.VERSION2, client_id=client_id, clean_session=True)
        self.client = client
        self.subscriptions = list(subscriptions)
        self.host, self.port = host, port
        self.messages = queue.Queue(maxsize=queue_size)
        self.connected = threading.Event()
        self.failure = None
        self.client.on_connect = self._on_connect
        self.client.on_disconnect = self._on_disconnect
        self.client.on_message = self._on_message
        self.client.reconnect_delay_set(min_delay=1, max_delay=5)

    def _on_connect(self, client, userdata, flags, reason_code, properties):
        if reason_code.is_failure:
            self.failure = RuntimeError(f"MQTT 연결 실패: {reason_code}")
            return
        for topic in self.subscriptions:
            rc, _ = client.subscribe(topic, qos=1)
            if rc != 0:
                self.failure = RuntimeError(f"MQTT 구독 실패: {topic}, rc={rc}")
                return
        self.connected.set()
        log.info("MQTT 구독 연결: %s:%s", self.host, self.port)

    def _on_disconnect(self, client, userdata, flags, reason_code, properties):
        self.connected.clear()

    def _on_message(self, client, userdata, msg):
        try:
            if len(msg.payload) > 1024 * 1024:
                raise ValueError("MQTT 입력이 1MiB를 초과했다")
            self.messages.put_nowait((msg.topic, bytes(msg.payload)))
        except (queue.Full, ValueError) as exc:
            self.failure = RuntimeError(f"MQTT 입력 큐 처리 실패: {exc}")

    def start(self):
        self.client.connect_async(self.host, self.port, keepalive=10)
        self.client.loop_start()

    def stop(self):
        self.client.disconnect()
        self.client.loop_stop()

    def drain(self, limit=512):
        if self.failure is not None:
            raise self.failure
        out = []
        for _ in range(limit):
            try:
                out.append(self.messages.get_nowait())
            except queue.Empty:
                break
        return out


class OpcUaRunner:
    def __init__(self, node, mqtt_input, endpoint=DEFAULT_ENDPOINT, server_factory=OpcUaStateServer, checkpoint=None):
        self.node, self.input = node, mqtt_input
        self.endpoint, self.server_factory = endpoint, server_factory
        self.ready = asyncio.Event()
        self.checkpoint = checkpoint

    async def step(self, server, dt_wall):
        # paho callback에서는 큐 적재만. 입력/시계/사건 소비는 이 루프만 수행한다.
        for topic, payload in self.input.drain():
            if self.checkpoint:
                self.checkpoint.accept_input(self.node, topic, payload)
            else:
                self.node.on_message(topic, payload)
        for topic, reason in self.node.ignored:
            log.warning("입력 거부 %s: %s", topic, reason)
        self.node.ignored.clear()
        events = self.node.advance(dt_wall, dt_wall)
        if self.checkpoint:
            # Commit state + stable event IDs before exposing either to external readers.
            observed = datetime.now(timezone.utc)
            event_start = observed - timedelta(seconds=self.node.f.now)
            prepared = server.events.prepare(events, event_start)
            self.checkpoint.save(self.node, prepared, max(server.revisions.values()) + 1)
            await server.update(self.node.f.observation_snapshot(), observed_at=observed)
            await server.append_events(events, event_start)
        else:
            await server.update(self.node.f.observation_snapshot())
            await server.append_events(events, self.node.f.start)
        await server.heartbeat(dt_wall)

    async def run(self, stop_event=None, duration=None, connect_timeout=10):
        if duration is not None and (not math.isfinite(duration) or duration <= 0):
            raise ValueError("duration은 양의 실제 초여야 한다")
        stop_event = stop_event or threading.Event()
        snapshot = self.node.f.observation_snapshot()
        if self.checkpoint:
            self.checkpoint.ensure_local_resume_safe(self.node)
            # The logical clock freezes during downtime; observation freshness does not.
            snapshot['timestamp'] = datetime.now(timezone.utc).isoformat()
        server = self.server_factory(snapshot, endpoint=self.endpoint, preview_only=False)
        if self.checkpoint:
            if self.checkpoint.events is not None:
                server.events = self.checkpoint.events
            if self.checkpoint.restored:
                server.revisions = {g: self.checkpoint.revision_floor + 1 for g in server.revisions}
            self.checkpoint.save(self.node, server.events, max(server.revisions.values()) + 1)
        try:
            async with server:
                self.input.start()
                wait_started = time.monotonic()
                while not self.input.connected.is_set():
                    if self.input.failure is not None:
                        raise self.input.failure
                    if stop_event.is_set():
                        return
                    if time.monotonic() - wait_started >= connect_timeout:
                        raise TimeoutError("MQTT 연결 시간 초과. MQTT 직접 출력으로 전환하지 않는다")
                    await asyncio.sleep(0.05)
                self.ready.set()
                started = last = time.monotonic()
                log.info("OPC UA 출력 준비: %s, 생산 MQTT publish 없음", self.endpoint)
                while not stop_event.is_set():
                    await asyncio.sleep(0.1)
                    now = time.monotonic()
                    dt, last = now - last, now
                    await self.step(server, dt)
                    if duration is not None and now - started >= duration:
                        break
        finally:
            await asyncio.to_thread(self.input.stop)
            self.ready.clear()
