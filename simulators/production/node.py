"""생산 시뮬레이터의 메시지 처리. MQTT 라이브러리를 모른다 → 받은 payload 를 넣고, 내보낼 메시지를 돌려받는다.

받는 것: `ontrack/v1/plan/released`(투입 계획), `ontrack/v1/fms/task`(AGV 가 싣고 내린 것, plan/T3-18.md §6.2 A안).
내는 것: 계약 메시지(vehicle/event, line/*/status, equip/*/status·event). **원래는 설비 DAS 가 OPC UA 노드를 읽어 만드는 메시지**이고,
직접 MQTT 변환은 임시 시험 모드(`--output mqtt`)만 사용한다. 기본 OPC UA 경로는 advance()의 사건을 DAS에 제공한다.
설비·라인 상태는 실제 DAS 처럼 1초마다 마지막 값을 다시 보낸다(통신 끊김 판정에 쓰이므로 실제 시각 기준).
"""
import json
from datetime import datetime, timezone

from production.contract import KST, to_message
from production.factory import Factory, PHYSICAL_ZONES

PLAN_TOPIC = "ontrack/v1/plan/released"
FMS_TASK_TOPIC = "ontrack/v1/fms/task"
RESEND_SEC = 1.0
PHYSICAL_TOPICS = {f'ontrack/v1/equip/{source}/status': source for source in PHYSICAL_ZONES}
PHYSICAL_STALE_SEC = 5.0


class ProductionNode:
    def __init__(self, factory: Factory, now_fn=lambda: datetime.now(timezone.utc)):
        self.f = factory
        self.now_fn = now_fn
        self.since_resend = 0.0
        self.seen_task_status = set()
        self.ignored = []  # 처리하지 못한 메시지(이유) — 시험·점검용
        self.wall_elapsed = 0.0
        self.physical_status = {}

    @property
    def subscriptions(self):
        return [PLAN_TOPIC, FMS_TASK_TOPIC, *PHYSICAL_TOPICS]

    def on_message(self, topic, payload):
        # 두 실물 원천은 공정 동결 입력만 사용한다. 배차·재배정은 FMS 책임이다.
        if topic not in self.subscriptions:
            return
        try:
            data = json.loads(payload)
        except (ValueError, TypeError):
            self.ignored.append((topic, "JSON 이 아니다"))
            return
        if not isinstance(data, dict):
            self.ignored.append((topic, "JSON 객체가 필요하다"))
            return
        if topic == PLAN_TOPIC:
            self._on_plan(data)
        elif topic == FMS_TASK_TOPIC:
            self._on_task(data)
        elif topic in PHYSICAL_TOPICS:
            self._on_physical(topic, data)

    def _on_physical(self, topic, data):
        source = PHYSICAL_TOPICS[topic]
        try:
            if data.get('equip_id') != source:
                raise ValueError('topic/equip_id 불일치')
            if not isinstance(data.get('msg_id'), str) or not data['msg_id'].strip():
                raise ValueError('msg_id 문자열이 필요하다')
            if not isinstance(data.get('ts'), str) or datetime.fromisoformat(data['ts']).tzinfo is None:
                raise ValueError('timezone을 포함한 ts가 필요하다')
            allowed = {'RUN','IDLE','STOP','FAULT'} if source == 'S1-PLC1' else {'RUN','STOP','FAULT'}
            if not isinstance(data.get('state'), str) or data['state'] not in allowed:
                raise ValueError('지원하지 않는 실물 state')
            self.physical_status[source] = (data['state'], self.wall_elapsed)
            self._apply_physical_stops()
        except (ValueError, TypeError) as exc:
            self.ignored.append((topic, f'실물 입력 거부: {exc}'))

    def _apply_physical_stops(self):
        for source, (state, received_at) in self.physical_status.items():
            stopped = state in {'STOP','FAULT'} or self.wall_elapsed-received_at >= PHYSICAL_STALE_SEC-1e-9
            self.f.set_external_stop(source, stopped)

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
        if data.get('type') == 'KIT_SUPPLY':
            self._on_kit_supply(data, task_id, status)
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

    def _on_kit_supply(self, data, task_id, status):
        """FMS #86: 완료한 실제 배송량을 반영. 수량 결정/상한 배차 정책은 FMS 책임."""
        key = (task_id, status)
        if status != 'COMPLETED' or key in self.seen_task_status:
            return
        try:
            station_id, kit, qty = data.get('to_station'), data.get('kit_code'), data.get('qty')
            station = self.f.m.stations.get(station_id) if isinstance(station_id, str) else None
            if not station or station.station_type != '키트 하역' or station.agv_kind != '부품':
                raise ValueError('to_station은 기준정보의 부품 AGV 키트 하역 station이어야 한다')
            if not isinstance(kit, str) or (station.zone_id, kit) not in self.f.m.initial_stock:
                raise ValueError('대상 셀/kit_code 조합이 재고 기준정보에 없다')
            if type(qty) is not int or not 1 <= qty <= 2**31-1:
                raise ValueError('qty는 1~2147483647 정수여야 한다')
            self.f.supply_kit(station.zone_id, kit, qty)
        except (ValueError, TypeError, KeyError) as exc:
            self.ignored.append((FMS_TASK_TOPIC, f'KIT_SUPPLY 보류: {exc}'))
            return
        self.seen_task_status.add(key)

    def advance(self, dt_sim, dt_wall):
        """실물 수신 timeout은 wall 경과, 작업 시간은 sim 경과. 모두 단일 owner에서 처리."""
        if dt_wall <= 0:
            self._apply_physical_stops()
            self.f.tick(dt_sim)
        else:
            end = self.wall_elapsed + dt_wall
            while self.wall_elapsed < end-1e-9:
                deadlines = [at+PHYSICAL_STALE_SEC for _, at in self.physical_status.values()
                             if at+PHYSICAL_STALE_SEC > self.wall_elapsed+1e-9]
                boundary = min([end, *deadlines])
                self._apply_physical_stops()
                self.f.tick(dt_sim*(boundary-self.wall_elapsed)/dt_wall)
                self.wall_elapsed = boundary
            self._apply_physical_stops()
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
