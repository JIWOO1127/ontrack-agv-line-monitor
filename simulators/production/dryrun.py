"""브로커 없이 코어를 돌려 보는 도구(--dry-run). 가짜 AGV 가 BF 에서 싣고 셀·Q1 에 내려 준다.

AGV 시뮬레이터·FMS 를 대신하는 것이므로 시간은 고정값이다(`pickup_delay` 후 싣고 `transit` 후 내린다).
"""
import json
from datetime import datetime, timezone

from common import masterdata
from production.contract import to_message
from production.events import BodyRegistered, Step
from production.factory import Factory


class StubAgv:
    def __init__(self, factory, pickup_delay=20.0, transit=30.0):
        self.f, self.pickup_delay, self.transit = factory, pickup_delay, transit
        self.todo = []  # (실행 시각, 동작, body_no, 인자)

    def see(self, events):
        for e in events:
            if not isinstance(e, Step):
                continue
            spec = self.f.bodies[e.body_no].spec if e.body_no in self.f.bodies else None
            if e.step_id == "BF" and e.phase == "ARRIVE":
                self.todo.append((e.t + self.pickup_delay, "pick", e.body_no, 1))
            elif e.step_id.startswith("S") and e.phase == "END" and e.result == "OK":
                self.todo.append((e.t + self.pickup_delay, "pick", e.body_no, 2))

    def act(self):
        now = self.f.now
        for item in sorted(x for x in self.todo if x[0] <= now):
            _, kind, body, arg = item
            self.todo.remove(item)
            if kind == "pick":
                if self.f.agv_picked_up(body, arg):
                    spec = self.f.bodies[body].spec
                    cell = self.f.m.specs[spec].default_cell
                    dest = (cell if arg == 1 and cell else "Q1")
                    self.todo.append((now + self.transit, "drop", body, dest))
                else:
                    self.todo.append((now + 1, "pick", body, arg))  # 아직 못 실음(예: 셀이 끝나기 전)
            else:
                if not self.f.agv_delivered(body, arg):
                    self.todo.append((now + 1, "drop", body, arg))


def run(spec="CARGO", qty=1, seed=0, ng_rate=0.0, max_sec=7200, pickup_delay=20.0, transit=30.0, out=print,
        master=None):
    m = master or masterdata.load()
    start = datetime(2026, 11, 16, 1, 0, 0, tzinfo=timezone.utc)  # 한국 시간 10:00
    f = Factory(m, start, seed=seed, ng_rate=ng_rate)
    f.apply_plan("PLAN-DRY-01", 1, [{"seq": 1, "spec": spec, "qty": qty, "planned_start": None, "priority": 0}])
    agv = StubAgv(f, pickup_delay, transit)
    lines = 0
    while f.now < max_sec and f.produced < qty:
        f.tick(1)
        events = f.drain()
        agv.see(events)
        agv.act()
        events += f.drain()
        for e in events:
            topic, body = to_message(e, start)
            out(f"{e.t:7.0f}s  {topic}  {json.dumps(body, ensure_ascii=False)}")
            lines += 1
    out(f"-- 끝: 출고 {f.produced}/{qty}대, {f.now:.0f}초, 메시지 {lines}건")
    return f.produced
