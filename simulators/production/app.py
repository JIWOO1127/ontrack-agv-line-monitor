"""생산 시뮬레이터 실행부(MQTT). paho-mqtt 에 닿는 곳은 이 파일뿐이다. 판단은 factory.py / node.py 가 한다."""
import logging
import threading
import time

import paho.mqtt.client as mqtt

from production.node import ProductionNode

log = logging.getLogger("production-sim")
TICK_SEC = 0.1


class ProductionRunner:
    def __init__(self, node: ProductionNode, host, port):
        self.node, self.host, self.port = node, host, port
        self.lock = threading.Lock()
        self.client = mqtt.Client(mqtt.CallbackAPIVersion.VERSION2, client_id="production-sim", clean_session=True)
        self.client.on_connect = self._on_connect
        self.client.on_message = self._on_message
        self.client.reconnect_delay_set(min_delay=1, max_delay=5)

    def start(self):
        self.client.connect_async(self.host, self.port, keepalive=10)
        self.client.loop_start()

    def _on_connect(self, client, userdata, flags, reason_code, properties):
        if reason_code.is_failure:
            log.error("접속 실패: %s", reason_code)
            return
        for t in self.node.subscriptions:
            client.subscribe(t, qos=1)  # plan/released 는 retained 라 접속하면 지금 계획이 온다
        log.info("접속 %s:%s, 구독 %s", self.host, self.port, self.node.subscriptions)

    def _on_message(self, client, userdata, msg):
        with self.lock:
            self.node.on_message(msg.topic, msg.payload)
            for topic, reason in self.node.ignored:
                log.warning("처리하지 않음 %s: %s", topic, reason)
            self.node.ignored.clear()

    def _send(self, messages):
        for topic, payload, qos, retain in messages:
            self.client.publish(topic, payload, qos=qos, retain=retain)

    def run(self, time_scale=1.0, stop_event=None):
        stop_event = stop_event or threading.Event()
        self.start()
        self._send(self.node.initial_messages())
        last = time.monotonic()
        try:
            while not stop_event.is_set():
                time.sleep(TICK_SEC)
                now = time.monotonic()
                wall, last = now - last, now
                with self.lock:
                    out = self.node.tick(wall * time_scale, wall)
                self._send(out)
        finally:
            self.client.disconnect()
            self.client.loop_stop()
            log.info("생산 시뮬레이터 종료(출고 %s대)", self.node.f.produced)
