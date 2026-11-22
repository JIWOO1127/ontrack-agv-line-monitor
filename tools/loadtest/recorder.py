"""기록용 구독자 (T3-XXX). backend와 따로 브로커에 붙어 사건 msg_id와 브로커 $SYS 값을 남긴다.

- 사건(QoS 1): vehicle/event, equip/+/event, fms/task, fms/assignment → events.jsonl
  나중에 DB의 msg_id와 대조해 유실을 센다(analyze.py reconcile).
- $SYS/broker/#: 브로커가 버린 메시지 수 등 → sys.jsonl ($SYS 주기는 브로커 설정, 기본값 확인 필요)

  python tools/loadtest/recorder.py --port 1884 --out <결과 폴더>
"""

from __future__ import annotations

import argparse
import json
import os
import signal
import sys
import threading
import time
from pathlib import Path

from loadgen import is_replica

EVENT_TOPICS = ("ontrack/v1/vehicle/event", "ontrack/v1/equip/+/event",
                "ontrack/v1/fms/task", "ontrack/v1/fms/assignment")
SYS_TOPIC = "$SYS/broker/#"


def event_record(topic: str, payload: bytes, recv_epoch: float) -> dict:
    """사건 메시지 하나 → 기록 1줄. 형식이 깨졌어도 버리지 않고 오류로 남긴다."""
    try:
        body = json.loads(payload)
    except (ValueError, UnicodeDecodeError) as e:
        return {"recv": recv_epoch, "topic": topic, "msg_id": None, "error": str(e)}
    source = body.get("equip_id") or ""
    return {"recv": recv_epoch, "topic": topic, "msg_id": body.get("msg_id"), "ts": body.get("ts"),
            "replica": is_replica(source)}


def main(argv: list[str] | None = None) -> int:
    import paho.mqtt.client as mqtt

    ap = argparse.ArgumentParser(description="사건 msg_id·$SYS 기록용 구독자")
    ap.add_argument("--host", default=os.environ.get("MQTT_HOST", "localhost"))
    ap.add_argument("--port", type=int, default=int(os.environ.get("MQTT_PORT", "1883")))
    ap.add_argument("--out", type=Path, required=True)
    ap.add_argument("--client-id", default="loadtest-recorder")
    args = ap.parse_args(argv)
    args.out.mkdir(parents=True, exist_ok=True)

    lock = threading.Lock()
    events = (args.out / "events.jsonl").open("a", encoding="utf-8")
    sysf = (args.out / "sys.jsonl").open("a", encoding="utf-8")
    stop = threading.Event()

    def on_connect(client, userdata, flags, reason_code, properties):
        client.subscribe([(t, 1) for t in EVENT_TOPICS] + [(SYS_TOPIC, 0)])
        print(f"연결 {reason_code}", file=sys.stderr)

    def on_message(client, userdata, msg):
        now = time.time()
        with lock:
            if msg.topic.startswith("$SYS/"):
                sysf.write(json.dumps({"recv": now, "topic": msg.topic,
                                       "value": msg.payload.decode("utf-8", "replace")}) + "\n")
            else:
                events.write(json.dumps(event_record(msg.topic, msg.payload, now), ensure_ascii=False) + "\n")

    client = mqtt.Client(mqtt.CallbackAPIVersion.VERSION2, client_id=args.client_id)
    client.on_connect = on_connect
    client.on_message = on_message
    client.connect(args.host, args.port, keepalive=30)
    client.loop_start()
    signal.signal(signal.SIGINT, lambda *_: stop.set())
    try:
        while not stop.wait(5):
            with lock:
                events.flush()
                sysf.flush()
    finally:
        client.loop_stop()
        client.disconnect()
        events.close()
        sysf.close()
    return 0


if __name__ == "__main__":
    sys.exit(main())
