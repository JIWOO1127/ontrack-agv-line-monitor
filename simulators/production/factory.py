"""생산 시뮬레이터 코어: 투입 계획대로 차를 한 대씩 넣어 IN → M1~M5 → BF → 셀 → Q1~Q3 → OUT 으로 흘린다.

- 시간은 tick(dt) 로만 흐른다(가짜 시계). 같은 seed 면 같은 결과.
- AGV 가 하는 일(BF 에서 싣기, 셀·Q1 에 내리기)은 agv_picked_up / agv_delivered 로 알려 준다.
  운영에서는 `fms/task` 의 TO_DROPOFF·COMPLETED 가 이 호출이 된다(plan/T3-18.md §6.2).
- 공정 순서·시간·셀 배정은 기준정보에서 읽고, 코드에 124 같은 숫자를 적지 않는다.
- 결품은 enforce_stock 옵션으로 모델한다. 부품 AGV 공급은 FMS 쪽 미구현이다.
- 메인 IN~M5 중 설비 고장은 메인 전체 작업·투입·이송을 동결한다. 셀·검사는 독립 진행한다.
"""
import random
from datetime import datetime, timedelta, timezone

from common.masterdata import MasterData
from production.events import BodyRegistered, EquipEvent, EquipStatus, LineStatus, Step

KST = timezone(timedelta(hours=9))
MAIN = ["IN", "M1", "M2", "M3", "M4", "M5"]
QUALITY = ["Q1", "Q2", "Q3"]
NG_CODE = {"cell": "NG01", "Q1": "NG05", "Q2": "NG06", "Q3": "NG07"}  # 기준정보 공통 코드 시트
PHYSICAL_EQUIPMENT = frozenset({"S1-PLC1", "Q-CV1"})  # 실물 DAS만 출력한다. 가상 생성/고장 주입 금지.
PHYSICAL_ZONES = {'S1-PLC1': ('S1',), 'Q-CV1': tuple(QUALITY)}
NO_START = {"IN", "BF", "OUT"}  # 라우팅 시트: 시작 시각이 없는 공정(IN 은 BODY_REGISTERED 로 대신)


class Body:
    def __init__(self, body_no, spec, plan_id, plan_seq):
        self.body_no, self.spec, self.plan_id, self.plan_seq = body_no, spec, plan_id, plan_seq
        self.zone = None
        self.state = "READY"   # PROCESSING | READY(끝났고 다음으로 갈 차례) | TRANSIT(AGV 가 싣고 감)
        self.left = 0.0
        self.attempt = 0
        self.transit_leg = None


class Factory:
    def __init__(self, master: MasterData, start: datetime, seed=0, ng_rate=0.0, rng=None, takt_sec=None,
                 enforce_stock=False):
        self.m = master
        self.start = start.astimezone(KST)
        self.now = 0.0
        self.rng = rng or random.Random(seed)
        self.ng_rate = ng_rate
        self.takt = float(takt_sec if takt_sec is not None else master.setting("정격 택트", 124))
        self.bf_capacity = int(master.setting("BF 버퍼 칸 수", 2))
        self.events = []
        self.produced = 0
        self.bodies = {}
        self.occupancy = {}     # zone_id -> [Body]
        self.plans = {}         # plan_id -> 적용한 version
        self.queue = []         # 아직 투입하지 않은 (정렬키, plan_id, seq*1000+unit, spec, planned_start 초)
        self.registered_units = set()  # (plan_id, seq*1000+unit): 이미 투입한 것
        self.since_register = self.takt  # 첫 차는 바로 투입
        self.entry_wait = []    # AGV 가 내렸는데 들어갈 자리가 아직 없는 차(AGV 가 기다리는 것으로 본다)
        self.counter = {}       # yymmdd -> 마지막 번호
        self.stock = dict(master.initial_stock)
        self.enforce_stock = enforce_stock  # 켜면 재고가 없는 셀은 시작하지 못하고 기다린다(결품)
        self.external_stops = set()  # 실제 시간/수신 유효성 판단은 node가 수행한다.
        # 공통 기준정보는 유지하되 실물 PLC/인버터는 코어의 가상 설비에서 제거한다.
        # 초기/주기 상태, 사건, snapshot, 고장 예약 모두 이 목록을 사용한다.
        self.equipment_by_zone = {
            zone: [(equip, material) for equip, material in items if equip not in PHYSICAL_EQUIPMENT]
            for zone, items in master.equipment_by_zone.items()
        }
        self.faults = {}        # equip_id -> alarm_code (지금 고장 난 설비)
        self._zone_of = {e: z for z, eqs in self.equipment_by_zone.items() for e, _ in eqs}
        self._schedule = []     # (시각, 순번, 함수) — 시험·시연용 예약(고장·공급)
        self._equip_state = {}
        self._line_state = {}

    # ---- 계획 ----
    def apply_plan(self, plan_id, version, items):
        """같은 plan_id: 오래된·같은 version 은 무시(중복 투입 없음), 새 version 은 아직 투입하지 않은 것만 바꾼다."""
        if plan_id in self.plans and version <= self.plans[plan_id]:
            return False
        for it in items:
            if it["spec"] not in self.m.specs:
                raise ValueError(f"없는 사양 {it['spec']}")
        self.plans[plan_id] = version
        self.queue = [q for q in self.queue if q[1] != plan_id]
        for it in items:
            for unit in range(1, int(it["qty"]) + 1):
                if (plan_id, it["seq"] * 1000 + unit) in self.registered_units:
                    continue
                ps = self._relative(it.get("planned_start"))
                key = (-int(it.get("priority") or 0), ps if ps is not None else float("inf"), it["seq"], unit)
                self.queue.append((key, plan_id, it["seq"] * 1000 + unit, it["spec"], ps))
        self.queue.sort()
        return True

    def _relative(self, planned_start):
        """planned_start(없음 | 시뮬레이션 시작 후 초 | ISO 시각 문자열)를 시작 후 초로."""
        if planned_start is None or isinstance(planned_start, (int, float)):
            return planned_start
        return (datetime.fromisoformat(planned_start) - self.start).total_seconds()

    # ---- 시간 ----
    def tick(self, dt):
        """dt 초를 흘린다(내부는 1초 이하 조각으로 나눠 순서가 늘 같게)."""
        left = float(dt)
        while left > 1e-9:
            step = min(1.0, left)
            self._advance(step)
            left -= step

    def drain(self):
        out, self.events = self.events, []
        return out

    def _advance(self, dt):
        self.now += dt
        self._run_schedule()
        if not self._main_halted():
            self.since_register += dt
        for body in list(self.bodies.values()):
            if body.state == "PROCESSING" and not self._halted(body.zone):  # 고장 난 공정은 시간이 멈춘다
                body.left -= dt
                if body.left <= 1e-9:
                    self._finish(body)
        self._start_waiting_for_kit()
        self._register()
        self._move_downstream_first()
        self._enter_waiting()
        self._line_status()

    # ---- 고장·결품(S14) ----
    def at(self, t, fn):
        """시뮬레이션 t 초에 fn() 을 부른다(고장·복구·공급 예약)."""
        self._schedule.append((float(t), len(self._schedule), fn))
        self._schedule.sort(key=lambda x: (x[0], x[1]))

    def _run_schedule(self):
        while self._schedule and self._schedule[0][0] <= self.now + 1e-9:
            self._schedule.pop(0)[2]()

    def inject_fault(self, equip_id, alarm_code="EQ_FAULT"):
        """설비가 고장 난다 → FAULT 이벤트·상태, 그 공정은 복구될 때까지 작업 시간이 멈춘다."""
        if equip_id not in self._zone_of:
            raise ValueError(f"없는 설비 {equip_id}")
        if equip_id in self.faults:
            return False
        self.faults[equip_id] = alarm_code
        self.events.append(EquipEvent(self.now, equip_id, "FAULT", alarm_code=alarm_code))
        self._refresh_fault_status(self._zone_of[equip_id])
        self._line_status()
        return True

    def recover(self, equip_id):
        if equip_id not in self.faults:
            return False
        del self.faults[equip_id]
        self.events.append(EquipEvent(self.now, equip_id, "RECOVER"))
        self._refresh_fault_status(self._zone_of[equip_id])
        self._line_status()
        return True

    def supply_kit(self, zone, kit_code, qty):
        """배송 완료/시연 공급. 배송량은 그대로 반영하며 공급량 결정은 FMS 책임."""
        if (not isinstance(zone, str) or not isinstance(kit_code, str)
                or (zone, kit_code) not in self.m.initial_stock or type(qty) is not int or qty <= 0):
            raise ValueError('기준정보의 셀/키트 조합과 양의 정수 수량이 필요하다')
        equip = next((e for e, mat in self.equipment_by_zone.get(zone, []) if mat), None)
        if not equip:
            raise ValueError('키트를 사용하는 가상 설비가 없다')
        supplied_stock = self.stock.get((zone, kit_code), 0) + qty
        if not -(2**31) <= supplied_stock < 2**31:
            raise ValueError('보충 후 재고가 OPC UA Int32 범위를 벗어난다')
        self.stock[(zone, kit_code)] = supplied_stock
        if equip:  # 재고가 늘어나는 쪽도 알린다(KIT_CONSUMED 만 있으면 화면 재고가 줄기만 한다)
            self.events.append(EquipEvent(self.now, equip, "KIT_SUPPLIED", kit_code=kit_code, qty=int(qty),
                                          stock=self.stock[(zone, kit_code)]))

    def _main_halted(self):
        return any(self._zone_of.get(e) in MAIN for e in self.faults)

    def _halted(self, zone):
        return any(zone in PHYSICAL_ZONES[source] for source in self.external_stops) or (zone in MAIN and self._main_halted()) or any(
            self._zone_of.get(e) == zone for e in self.faults)

    def set_external_stop(self, source, stopped):
        """확정된 실물 입력의 해당 공정만 동결. 배차 판단·실물 출력 없음."""
        if source not in PHYSICAL_ZONES or type(stopped) is not bool:
            raise ValueError('지원하는 실물 source와 boolean 정지 값이 필요하다')
        if (source in self.external_stops) == stopped:
            return
        if stopped:
            self.external_stops.add(source)
        else:
            self.external_stops.discard(source)
        for zone in PHYSICAL_ZONES[source]:
            self._equip_status(zone)

    def _refresh_fault_status(self, zone):
        # 메인 공통 정지의 영향을 받는 다른 구역도 함께 갱신한다.
        for affected in MAIN if zone in MAIN else [zone]:
            self._equip_status(affected)

    def _needs_kit(self, body):
        zone = body.zone
        kit, per = self.m.kit_per_vehicle.get(body.spec, (None, 0))
        if not (self.enforce_stock and kit and zone.startswith("S") and body.attempt == 0):
            return False
        return self.stock.get((zone, kit), 0) < per

    def _start_waiting_for_kit(self):
        for body in list(self.bodies.values()):
            if body.state in {"WAIT_KIT", "WAIT_EQUIPMENT"} and not self._halted(body.zone) and not self._needs_kit(body):
                self._start(body)

    # ---- 투입 ----
    def _register(self):
        if self._main_halted() or not self.queue or self.since_register < self.takt or self.occupancy.get("IN"):
            return
        key, plan_id, seq_unit, spec, planned_start = self.queue[0]
        if planned_start is not None and self.now < planned_start:
            return
        self.queue.pop(0)
        self.registered_units.add((plan_id, seq_unit))
        self.since_register = 0.0
        day = self._clock().strftime("%y%m%d")
        n = self.counter.get(day, 0) + 1
        self.counter[day] = n
        body = Body(f"PV5-{day}-{n:04d}", spec, plan_id, seq_unit // 1000)
        self.bodies[body.body_no] = body
        self.events.append(BodyRegistered(self.now, body.body_no, spec, plan_id, body.plan_seq))
        self._enter(body, "IN")

    # ---- 이동 ----
    def _move_downstream_first(self):
        order = ["Q3", "Q2", "Q1", "M5", "M4", "M3", "M2", "M1", "IN"]
        for zone in order:
            if self._halted(zone):
                continue
            for body in list(self.occupancy.get(zone, [])):
                if body.state != "READY":
                    continue
                nxt = {"IN": "M1", "M1": "M2", "M2": "M3", "M3": "M4", "M4": "M5", "M5": "BF",
                       "Q1": "Q2", "Q2": "Q3", "Q3": "OUT"}[zone]
                if self._has_room(nxt):
                    self._leave(body)
                    self._enter(body, nxt)

    def _enter_waiting(self):
        for body, zone in list(self.entry_wait):
            if self._has_room(zone):
                self.entry_wait.remove((body, zone))
                self._enter(body, zone)

    def _has_room(self, zone):
        cap = self.bf_capacity if zone == "BF" else 1
        return zone == "OUT" or len(self.occupancy.get(zone, [])) < cap

    def _leave(self, body):
        self.occupancy[body.zone].remove(body)
        self._equip_status(body.zone)

    def _enter(self, body, zone):
        body.zone = zone
        body.attempt = 0  # 공정마다 새로 센다(재작업은 같은 공정에서 START 를 다시 부른 것)
        self.occupancy.setdefault(zone, []).append(body)
        if zone != "IN":
            self.events.append(Step(self.now, body.body_no, zone, "ARRIVE"))
        if zone == "BF":
            body.state = "READY"  # AGV 가 올 때까지 기다린다. 다음 이동은 agv_picked_up
            return
        if zone == "OUT":
            self.events.append(Step(self.now, body.body_no, "OUT", "END"))
            self.occupancy[zone].remove(body)
            del self.bodies[body.body_no]
            self.produced += 1
            return
        if zone == "IN":
            body.state = "READY"
            return
        self._start(body)

    def _start(self, body):
        zone = body.zone
        if self._halted(zone):
            body.state = "WAIT_EQUIPMENT"
            self._equip_status(zone)
            return
        if self._needs_kit(body):  # 결품: ARRIVE 는 했지만 키트가 올 때까지 START 하지 못한다
            body.state = "WAIT_KIT"
            self._equip_status(zone)
            return
        body.state = "PROCESSING"
        body.left = self._cycle(zone, body)
        body.attempt += 1
        self.events.append(Step(self.now, body.body_no, zone, "START"))
        if zone in self.equipment_by_zone and zone.startswith("S") and body.attempt == 1:
            self._consume_kit(body, zone)
        self._equip_status(zone)

    def _cycle(self, zone, body):
        c = self.m.zones[zone].cycle_sec
        if c is None:  # S4: 들어온 사양의 기본 셀과 같은 시간
            c = self.m.zones[self.m.specs[body.spec].default_cell].cycle_sec
        return c

    def _finish(self, body):
        zone = body.zone
        judged = zone in QUALITY or zone.startswith("S")
        if not judged:
            self.events.append(Step(self.now, body.body_no, zone, "END"))
            body.state = "READY"
            self._equip_status(zone)
            return
        ng = self.rng.random() < self.ng_rate
        result = "NG" if ng else "OK"
        code = NG_CODE["cell" if zone.startswith("S") else zone] if ng else None
        judges = [e for e, _ in self.equipment_by_zone.get(zone, []) if "PLC" not in e]
        judge_equip = judges[-1] if judges else None  # ② 체결·시험 설비(S1 의 PLC 는 운전 상태만 낸다)
        if judge_equip:
            self.events.append(EquipEvent(self.now, judge_equip, "JUDGMENT", body.body_no, result, code))
        self.events.append(Step(self.now, body.body_no, zone, "END", result, code))
        if ng:  # 같은 공정에서 START → END 를 다시(ARRIVE 없음)
            self._start(body)
            return
        body.state = "READY"
        body.attempt = 0
        self._equip_status(zone)

    # ---- AGV 가 알려 주는 것 ----
    def agv_picked_up(self, body_no, leg):
        """leg 1: BF 에서 실었다 → BF END, 칸이 빈다. leg 2: 셀에서 실었다 → 셀이 빈다."""
        body = self.bodies.get(body_no)
        if body is None or body.state == "TRANSIT":
            return False
        if leg == 1 and body.zone == "BF":
            self.events.append(Step(self.now, body.body_no, "BF", "END"))
        elif leg == 2 and body.zone.startswith("S") and body.state == "READY":
            pass
        else:
            return False
        self._leave(body)
        body.state = "TRANSIT"
        body.transit_leg = leg
        body.zone = None
        self._line_status()
        return True

    def agv_delivered(self, body_no, zone):
        """AGV 가 셀(또는 CHASSIS 는 Q1)에 내렸다 → 그 공정이 시작된다."""
        body = self.bodies.get(body_no)
        if body is None or body.state != "TRANSIT" or zone not in self.m.zones:
            return False
        rule = self.m.specs[body.spec]
        allowed = ({rule.default_cell, rule.overflow_cell} - {None}) if body.transit_leg == 1 else {"Q1"}
        if body.transit_leg == 1 and rule.default_cell is None:
            allowed = {"Q1"}
        if zone not in allowed:
            return False
        if not self._has_room(zone):
            # FMS 는 Q1 같은 다음 공정의 점유를 모른 채 내보낸다 → 차는 입구에서 기다렸다가 자리가 나면 들어간다
            body.state = "WAIT_ENTRY"
            self.entry_wait.append((body, zone))
            return True
        self._enter(body, zone)
        return True

    # ---- 보고 ----
    def _consume_kit(self, body, zone):
        kit, per = self.m.kit_per_vehicle.get(body.spec, (None, 0))
        if not kit:
            return
        key = (zone, kit)
        self.stock[key] = self.stock.get(key, 0) - per
        equip = next((e for e, mat in self.equipment_by_zone.get(zone, []) if mat), None)
        if equip:
            self.events.append(EquipEvent(self.now, equip, "KIT_CONSUMED", body.body_no, kit_code=kit,
                                          stock=self.stock[key]))

    def _equip_status(self, zone):
        for equip_id, _ in self.equipment_by_zone.get(zone, []):
            state = self._compute_equip(zone, equip_id)
            if self._equip_state.get(equip_id) != state:
                self._equip_state[equip_id] = state
                self.events.append(EquipStatus(self.now, equip_id, state[0], state[1], state[2]))

    def _compute_equip(self, zone, equip_id):
        body = next(iter(self.occupancy.get(zone, [])), None)
        if equip_id in self.faults:
            return ("FAULT", body.body_no if body else None, self.faults[equip_id])
        if self._halted(zone):
            return ("STOP", body.body_no if body else None, None)
        if body and body.state == "PROCESSING":
            return ("RUN", body.body_no, None)
        return ("IDLE", body.body_no if body else None, None)

    def _line_state_of(self):
        """메인 공통 고장 = IN~M5 STOP, BF 만차의 M5 막힘은 BLOCKED."""
        occupied = len(self.occupancy.get("BF", []))
        blocked = any(b.state == "READY" for b in self.occupancy.get("M5", [])) and occupied >= self.bf_capacity
        new = {"BF": ("RUN", occupied)}
        for zone in ("IN", "M1", "M2", "M3", "M4", "M5"):  # OnTrack 은 IN~BF 구역마다 line 상태가 와야 통신 끊김으로 보지 않는다
            if self._halted(zone):
                new[zone] = ("STOP", None)
            else:
                new[zone] = ("BLOCKED" if zone == "M5" and blocked else "RUN", None)
        return new

    def _line_event(self, zone, state, occ):
        reason = {"BLOCKED": "물류(BF 만차)", "STOP": "설비"}.get(state)
        return LineStatus(self.now, zone, state, occ, self.bf_capacity if zone == "BF" else None, reason)

    def _line_status(self):
        for zone, (state, occ) in self._line_state_of().items():
            if self._line_state.get(zone) != (state, occ):
                self._line_state[zone] = (state, occ)
                self.events.append(self._line_event(zone, state, occ))

    def observation_snapshot(self):
        """출력 어댑터용 독립 복사본. 사건 큐를 소비하지 않는다.

        호출자는 tick/입력과 같은 single-writer 경계에서 읽어야 한다.
        내부 관측 모델이며 OPC UA NodeId나 MQTT payload 계약이 아니다.
        실물 PLC/인버터를 제외한 가상 설비를 관측한다. 나머지 출력 원천 필터는 어댑터 책임이다.
        """
        equipments = []
        for zone in sorted(self.equipment_by_zone):
            for equip_id, _ in sorted(self.equipment_by_zone[zone]):
                state, body, alarm = self._compute_equip(zone, equip_id)
                equipments.append({"equip_id": equip_id, "zone_id": zone,
                                   "state": state, "current_body_no": body, "alarm_code": alarm})
        equipments.sort(key=lambda row: row["equip_id"])
        lines = []
        for zone, (state, occupied) in sorted(self._line_state_of().items()):
            event = self._line_event(zone, state, occupied)
            lines.append({"zone_id": zone, "state": state, "occupied": occupied,
                          "capacity": event.capacity, "stop_reason": event.stop_reason})
        inventories = [{"cell_id": cell, "kit_code": kit, "stock": stock}
                       for (cell, kit), stock in sorted(self.stock.items())]
        return {"sim_time_s": self.now, "timestamp": self._clock().isoformat(timespec="milliseconds"),
                "out_count": self.produced,
                "equipments": equipments, "lines": lines, "inventories": inventories}

    def status_snapshot(self):
        """지금의 설비·라인 상태. 설비 DAS 처럼 1초마다 마지막 값을 다시 보낼 때 쓴다(없던 설비는 IDLE)."""
        out = []
        for zone in self.equipment_by_zone:
            for equip_id, _ in self.equipment_by_zone[zone]:
                state, body, alarm = self._equip_state.get(equip_id, ("IDLE", None, None))
                out.append(EquipStatus(self.now, equip_id, state, body, alarm))
        for zone, (state, occ) in self._line_state_of().items():
            out.append(self._line_event(zone, state, occ))
        return out

    def _clock(self):
        return self.start + timedelta(seconds=self.now)
