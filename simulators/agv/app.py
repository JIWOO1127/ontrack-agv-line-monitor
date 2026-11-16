"""AGV 시뮬레이터 실행부: AGV 마다 MQTT 클라이언트 하나(Last Will 가 AGV 별이어야 하므로).

paho-mqtt 에 닿는 곳은 이 파일뿐이다. 판단은 vehicle.py / node.py 가 한다.
"""
import logging
import threading
import time

import paho.mqtt.client as mqtt

from agv.node import AgvNode
from agv.vehicle import AgvVehicle

log = logging.getLogger("agv-sim")
TICK_SEC = 0.1


class AgvRunner:
    def __init__(self, node: AgvNode, host, port):
        self.node = node
        self.host, self.port = host, port
        self.lock = threading.Lock()
        self.dropped = False
        self.client = mqtt.Client(mqtt.CallbackAPIVersion.VERSION2, client_id=f"agv-sim-{node.agv_id}",
                                  clean_session=True)
        self._set_will()
        self.client.on_connect = self._on_connect
        self.client.on_message = self._on_message
        self.client.on_disconnect = self._on_disconnect
        self.client.reconnect_delay_set(min_delay=1, max_delay=5)

    def _set_will(self):
        topic, payload, qos, retain = self.node.last_will()
        self.client.will_set(topic, payload, qos=qos, retain=retain)

    def start(self):
        self._set_will()  # 접속하는 시각이 Last Will 의 timestamp 가 된다
        self.client.connect_async(self.host, self.port, keepalive=5)  # 접속을 기다리지 않는다(AGV 여럿이 동시에 붙는다)
        self.client.loop_start()

    def _on_connect(self, client, userdata, flags, reason_code, properties):
        if reason_code.is_failure:
            log.error("%s 접속 실패: %s", self.node.agv_id, reason_code)
            return
        for t in self.node.subscriptions:
            client.subscribe(t, qos=1)
        self._send(self.node.connection_message("ONLINE"))
        log.info("%s 접속, 구독 %s", self.node.agv_id, self.node.subscriptions)

    def _on_disconnect(self, client, userdata, flags, reason_code, properties):
        self._set_will()  # 자동 재접속 때 쓸 Will 을 지금 시각으로 다시 만든다
        if not self.dropped:
            log.warning("%s 연결이 끊겼다: %s", self.node.agv_id, reason_code)

    def _on_message(self, client, userdata, msg):
        with self.lock:
            out = self.node.on_message(msg.topic, msg.payload)
        for m in out:
            self._send(m)

    def _send(self, message):
        topic, payload, qos, retain = message
        if not self.dropped:
            self.client.publish(topic, payload, qos=qos, retain=retain)

    def tick(self, dt):
        with self.lock:
            out = self.node.tick(dt)
        for m in out:
            self._send(m)

    def drop(self):
        """통신 끊김 시험: DISCONNECT 없이 소켓을 닫는다 → 브로커가 Last Will(CONNECTIONBROKEN)을 낸다."""
        self.dropped = True
        self.client.loop_stop()
        sock = self.client.socket()
        if sock is not None:
            sock.close()
        log.warning("%s: 통신을 끊었다(state 발행 중단, Last Will 대기)", self.node.agv_id)

    def stop(self):
        if not self.dropped:
            self._send_now(self.node.connection_message("OFFLINE"))
            self.client.disconnect()
            self.client.loop_stop()

    def _send_now(self, message):
        topic, payload, qos, retain = message
        self.client.publish(topic, payload, qos=qos, retain=retain).wait_for_publish(2)


def run(master, host, port, kinds=None, disabled=(), drops=None, dwell_sec=5.0, battery=100.0,
        time_scale=1.0, stop_event=None):
    """drops: {agv_id: 몇 초 뒤에 통신을 끊을지}. disabled: 아예 켜지 않는 AGV."""
    drops = dict(drops or {})
    stop_event = stop_event or threading.Event()
    runners = []
    for spec in master.agvs:
        if spec.agv_id in disabled or (kinds and spec.agv_kind not in kinds):
            log.info("%s 는 켜지 않는다", spec.agv_id)
            continue
        vehicle = AgvVehicle(spec, master, dwell_sec=dwell_sec, battery=battery)
        runner = AgvRunner(AgvNode(vehicle), host, port)
        runner.start()
        runners.append(runner)
    started = time.monotonic()
    last = started
    try:
        while not stop_event.is_set():
            time.sleep(TICK_SEC)
            now = time.monotonic()
            dt, last = (now - last) * time_scale, now
            for r in runners:
                if r.dropped:
                    continue
                at = drops.get(r.node.agv_id)
                if at is not None and now - started >= at:
                    r.drop()
                    continue
                r.tick(dt)
    finally:
        for r in runners:
            r.stop()
    return runners
