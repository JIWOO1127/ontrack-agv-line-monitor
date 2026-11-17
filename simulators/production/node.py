"""생산 시뮬레이터의 메시지 처리. MQTT 라이브러리를 모른다 → 받은 payload 를 넣고, 내보낼 메시지를 돌려받는다.

받는 것: `ontrack/v1/plan/released`(투입 계획), `ontrack/v1/fms/task`(AGV 가 싣고 내린 것, plan/T3-18.md §6.2 A안).
내는 것: 계약 메시지(vehicle/event, line/*/status, equip/*/status·event). **원래는 설비 DAS 가 OPC UA 노드를 읽어 만드는 메시지**이고,
DAS(T3-9)가 아직 없어 통합 시험용으로 이 노드가 대신 낸다(`--output mqtt`). OPC UA 출력(P2)이 생기면 그쪽이 기본이 된다.
설비·라인 상태는 실제 DAS 처럼 1초마다 마지막 값을 다시 보낸다(통신 끊김 판정에 쓰이므로 실제 시각 기준).
"""
import json
from datetime import datetime, timezone

from production.contract import KST, to_message
from production.factory import Factory

PLAN_TOPIC = "ontrack/v1/plan/released"
FMS_TASK_TOPIC = "ontrack/v1/fms/task"
RESEND_SEC = 1.0


class ProductionNode:
    def __init__(self, factory: Factory, now_fn=lambda: datetime.now(timezone.utc)):
        self.f = factory
        self.now_fn = now_fn
        self.since_resend = 0.0
        self.seen_task_status = set()
        self.ignored = []  # 처리하지 못한 메시지(이유) — 시험·점검용

    @property
    def subscriptions(self):
        return [PLAN_TOPIC, FMS_TASK_TOPIC]

    def on_message(self, topic, payload):
        try:
            data = json.loads(payload)
        except (ValueError, TypeError):
            self.ignored.append((topic, "JSON 이 아니다"))
            return
        if topic == PLAN_TOPIC:
            self._on_plan(data)
        elif topic == FMS_TASK_TOPIC:
            self._on_task(data)

    def _on_plan(self, data):
        try:
            self.f.apply_plan(data["plan_id"], int(data["version"]), data.get("items") or [])
        except (KeyError, ValueError, TypeError) as e:
            self.ignored.append((PLAN_TOPIC, f"계획을 받을 수 없다: {e}"))

    def _on_task(self, data):
        """fms/task: TO_DROPOFF = 싣고 출발(BF·셀이 비고), COMPLETED = 도착지에 내림(그 공정 시작)."""
        key = (data.get("task_id"), data.get("status"))
        if key in self.seen_task_status or not key[0] or not data.get("body_no"):
            return
        self.seen_task_status.add(key)
        try:
            leg = int(data["task_id"].rsplit("-L", 1)[1])
        except (IndexError, ValueError):
            self.ignored.append((FMS_TASK_TOPIC, f"task_id 형식을 모른다: {data.get('task_id')}"))
            return
        body, status = data["body_no"], data["status"]
        if status == "TO_DROPOFF":
            if not self.f.agv_picked_up(body, leg):
                self.ignored.append((FMS_TASK_TOPIC, f"{body} leg {leg} 싣기를 받을 수 없다"))
        elif status == "COMPLETED":
            station = self.f.m.stations.get(data.get("to_station"))
            zone = station.zone_id if station else None
            if zone is None or not self.f.agv_delivered(body, zone):
                self.ignored.append((FMS_TASK_TOPIC, f"{body} leg {leg} 내리기를 받을 수 없다: {data.get('to_station')}"))

    def tick(self, dt_sim, dt_wall):
        """시뮬레이션 dt_sim 초(배속 적용)와 실제 dt_wall 초가 흘렀다. 내보낼 메시지 [(topic, payload, qos, retain)]."""
        self.f.tick(dt_sim)
        events = self.f.drain()
        self.since_resend += dt_wall
        if self.since_resend >= RESEND_SEC - 1e-9:
            self.since_resend = 0.0
            events += self.f.status_snapshot()
        return [self._wire(e) for e in events]

    def initial_messages(self):
        return [self._wire(e) for e in self.f.status_snapshot()]

    def _wire(self, event):
        ts = self.now_fn().astimezone(KST).isoformat(timespec="milliseconds")
        topic, body = to_message(event, self.f.start, ts=ts)
        return (topic, json.dumps(body, ensure_ascii=False), 1, topic.endswith("/status"))
