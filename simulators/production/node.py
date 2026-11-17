"""생산 시뮬레이터의 메시지 처리. MQTT 라이브러리를 모른다 → 받은 payload 를 넣고, 내보낼 메시지를 돌려받는다.

받는 것: `ontrack/v1/plan/released`(투입 계획), `ontrack/v1/fms/task`(AGV 가 싣고 내린 것, plan/T3-18.md §6.2 A안).
내는 것: 계약 메시지(vehicle/event, line/*/status, equip/*/status·event). **원래는 설비 DAS 가 OPC UA 노드를 읽어 만드는 메시지**이고,
직접 MQTT 변환은 임시 시험 모드(`--output mqtt`)만 사용한다. 기본 OPC UA 경로는 advance()의 사건을 DAS에 제공한다.
설비·라인 상태는 실제 DAS 처럼 1초마다 마지막 값을 다시 보낸다(통신 끊김 판정에 쓰이므로 실제 시각 기준).
"""
import json
import time
from collections import OrderedDict
from datetime import datetime, timezone

from production.contract import KST, to_message
from production.factory import Factory

PLAN_TOPIC = "ontrack/v1/plan/released"
FMS_TASK_TOPIC = "ontrack/v1/fms/task"
RESEND_SEC = 1.0
EQUIPMENT_TOPICS = {"ontrack/v1/equip/S1-PLC1/status": "S1-PLC1",
                    "ontrack/v1/equip/Q-CV1/status": "Q-CV1"}
EQUIPMENT_STALE_SEC = 5.0


class ProductionNode:
    def __init__(self, factory: Factory, now_fn=lambda: datetime.now(timezone.utc), monotonic_fn=time.monotonic,
                 require_equipment=False):
        self.f = factory
        self.now_fn = now_fn
        self.monotonic_fn = monotonic_fn
        # 정식 CLI는 최초 실물 상태 전에도 동결한다. 코어/단독 시험은 명시적으로 옵트아웃한다.
        if require_equipment:
            for equip in EQUIPMENT_TOPICS.values():
                self.f.set_equipment_input(equip, None)
        self.equipment_last_received = {}
        self.equipment_source_times = {}
        self.equipment_seen = OrderedDict()
        self.since_resend = 0.0
        self.seen_task_status = set()
        self.ignored = []  # 처리하지 못한 메시지(이유) — 시험·점검용

    @property
    def subscriptions(self):
        return [PLAN_TOPIC, FMS_TASK_TOPIC, *EQUIPMENT_TOPICS]

    def on_message(self, topic, payload, received_at=None, retained=False):
        try:
            data = json.loads(payload)
        except (ValueError, TypeError):
            self.ignored.append((topic, "JSON 이 아니다"))
            return
        if not isinstance(data, dict):
            self.ignored.append((topic, "JSON 객체가 필요하다"))
            if topic in EQUIPMENT_TOPICS:
                self.f.set_equipment_input(EQUIPMENT_TOPICS[topic], None)
            return
        if topic in EQUIPMENT_TOPICS:
            self._on_equipment(topic, data, received_at, retained)
        elif topic == PLAN_TOPIC:
            self._on_plan(data)
        elif topic == FMS_TASK_TOPIC:
            self._on_task(data)

    def _on_equipment(self, topic, data, received_at, retained):
        equip = EQUIPMENT_TOPICS[topic]
        try:
            mid, state = data["msg_id"], data["state"]
            if not isinstance(mid, str) or not mid or data.get("equip_id") != equip:
                raise ValueError("msg_id/equip_id 불일치")
            if not isinstance(state, str) or state not in {"RUN", "IDLE", "STOP", "FAULT"}:
                raise ValueError("알 수 없는 실물 상태")
            stamp = datetime.fromisoformat(data["ts"])
            if stamp.tzinfo is None or stamp.utcoffset() is None:
                raise ValueError("시간대가 포함된 ts가 필요하다")
            key = (equip, mid)
            if key in self.equipment_seen:
                return
            previous = self.equipment_source_times.get(equip)
            if previous is not None and stamp < previous:
                self.ignored.append((topic, "역순 실물 상태 무시"))
                return
            self.equipment_seen[key] = True
            if len(self.equipment_seen) > 10000:
                self.equipment_seen.popitem(last=False)
            self.equipment_source_times[equip] = stamp
            received = self.monotonic_fn() if received_at is None else received_at
            self.equipment_last_received[equip] = received
            # 오래된 retained RUN으로 재기동 시 공정을 시작하지 않는다.
            age = (self.now_fn() - stamp).total_seconds()
            fresh = not retained or -5 <= age < EQUIPMENT_STALE_SEC
            self.f.set_equipment_input(equip, state if fresh else None)
        except (KeyError, ValueError, TypeError, OverflowError) as exc:
            self.f.set_equipment_input(equip, None)
            self.ignored.append((topic, f"실물 상태 거부: {exc}"))

    def check_equipment_freshness(self):
        now = self.monotonic_fn()
        for equip, received in self.equipment_last_received.items():
            if now - received >= EQUIPMENT_STALE_SEC and self.f.equipment_inputs.get(equip) is not None:
                self.f.set_equipment_input(equip, None)

    def _on_plan(self, data):
        try:
            self.f.apply_plan(data["plan_id"], int(data["version"]), data.get("items") or [])
        except (KeyError, ValueError, TypeError) as e:
            self.ignored.append((PLAN_TOPIC, f"계획을 받을 수 없다: {e}"))

    def _on_task(self, data):
        """TO_DROPOFF=픽업, COMPLETED=배송. 실패한 입력은 멱등 키를 선점하지 않는다."""
        task_id, status, body = data.get("task_id"), data.get("status"), data.get("body_no")
        if not isinstance(task_id, str) or not task_id or not isinstance(status, str):
            self.ignored.append((FMS_TASK_TOPIC, "문자열 task_id/status가 필요하다"))
            return
        if data.get("type") not in (None, "BODY_TRANSFER") or status not in {"TO_DROPOFF", "COMPLETED"}:
            return
        if not isinstance(body, str) or not body:
            self.ignored.append((FMS_TASK_TOPIC, "body_no 문자열이 필요하다"))
            return
        key = (task_id, status)
        if key in self.seen_task_status:
            return
        try:
            leg = data.get("leg")
            if leg is None:  # 기존 FMS fixture 호환. 새 계약은 명시적 leg 사용.
                leg = int(task_id.rsplit("-L", 1)[1])
            if isinstance(leg, bool) or not isinstance(leg, int) or leg not in {1, 2}:
                raise ValueError("leg는 1 또는 2여야 한다")
        except (IndexError, ValueError, TypeError):
            self.ignored.append((FMS_TASK_TOPIC, f"운반 구간을 모른다: {task_id}"))
            return
        accepted = False
        if status == "TO_DROPOFF":
            accepted = self.f.agv_picked_up(body, leg)
        else:
            station_id = data.get("to_station")
            station = self.f.m.stations.get(station_id) if isinstance(station_id, str) else None
            if station and station.zone_id is not None:
                accepted = self.f.agv_delivered(body, station.zone_id)
        if accepted:
            self.seen_task_status.add(key)
        else:
            self.ignored.append((FMS_TASK_TOPIC, f"{body} leg {leg} {status}를 받을 수 없다"))

    def advance(self, dt_sim, dt_wall):
        """단일 owner에서 입력 신선도·코어 tick·사건 drain. 전송 방식과 독립적."""
        self.check_equipment_freshness()
        self.f.tick(dt_sim)
        events = self.f.drain()
        self.since_resend += dt_wall
        if self.since_resend >= RESEND_SEC - 1e-9:
            self.since_resend = 0.0
            events += self.f.status_snapshot()
        return events

    def tick(self, dt_sim, dt_wall):
        """기존 임시 MQTT 출력. OPC UA runner는 advance만 사용한다."""
        return [self._wire(e) for e in self.advance(dt_sim, dt_wall)]

    def initial_messages(self):
        return [self._wire(e) for e in self.f.status_snapshot()]

    def _wire(self, event):
        ts = self.now_fn().astimezone(KST).isoformat(timespec="milliseconds")
        topic, body = to_message(event, self.f.start, ts=ts)
        return (topic, json.dumps(body, ensure_ascii=False), 1, topic.endswith("/status"))
