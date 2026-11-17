import random
import unittest
from datetime import datetime, timezone

from common import masterdata
from production.events import BodyRegistered, EquipEvent, LineStatus, Step
from production.factory import Factory

M = masterdata.load()
START = datetime(2026, 11, 16, 1, 0, 0, tzinfo=timezone.utc)  # 한국 시간 10:00


class ScriptedRandom:
    """random() 이 미리 정한 값을 차례로 낸다(NG 를 정확한 곳에 넣으려고)."""

    def __init__(self, values):
        self.values = list(values)

    def random(self):
        return self.values.pop(0) if self.values else 0.99


def plan(spec="CARGO", qty=1, seq=1, **extra):
    return [dict({"seq": seq, "spec": spec, "qty": qty, "planned_start": None, "priority": 0}, **extra)]


def make(**kw):
    return Factory(M, START, **kw)


def steps(events, body=None):
    return [(round(e.t), e.step_id, e.phase, e.result) for e in events
            if isinstance(e, Step) and (body is None or e.body_no == body)]


def run_until(f, cond, limit=20000):
    out = []
    for _ in range(limit):
        f.tick(1)
        out += f.drain()
        if cond(f, out):
            return out
    raise AssertionError("조건이 오지 않았다")


class RegistrationTest(unittest.TestCase):
    def test_bodies_are_registered_one_per_takt_with_contract_numbers(self):
        f = make()
        f.apply_plan("PLAN-1", 1, plan(qty=3))
        out = run_until(f, lambda f, o: sum(isinstance(e, BodyRegistered) for e in o) == 3)
        reg = [e for e in out if isinstance(e, BodyRegistered)]
        self.assertEqual(["PV5-261116-0001", "PV5-261116-0002", "PV5-261116-0003"], [r.body_no for r in reg])
        self.assertEqual([1, 1, 1], [r.plan_seq for r in reg])
        self.assertEqual({"PLAN-1"}, {r.plan_id for r in reg})
        self.assertEqual(["CARGO"] * 3, [r.spec for r in reg])
        self.assertEqual([1, 125, 249], [round(r.t) for r in reg], "첫 차는 바로, 이후 택트(124초)마다")

    def test_same_plan_twice_makes_no_duplicates_and_older_version_is_ignored(self):
        f = make()
        self.assertTrue(f.apply_plan("PLAN-1", 2, plan(qty=1)))
        self.assertFalse(f.apply_plan("PLAN-1", 2, plan(qty=5)), "같은 version")
        self.assertFalse(f.apply_plan("PLAN-1", 1, plan(qty=5)), "오래된 version")
        out = run_until(f, lambda f, o: f.produced >= 0 and f.now > 600)
        self.assertEqual(1, sum(isinstance(e, BodyRegistered) for e in out))

    def test_new_version_replaces_only_units_not_yet_registered(self):
        f = make()
        f.apply_plan("PLAN-1", 1, plan(qty=3))
        run_until(f, lambda f, o: f.now >= 130)  # 2대 투입
        f.apply_plan("PLAN-1", 2, plan(qty=2))   # 3대 → 2대: 이미 투입한 2대는 그대로, 남은 것 없음
        out = run_until(f, lambda f, o: f.now > 900)
        self.assertEqual(0, sum(isinstance(e, BodyRegistered) for e in out))

    def test_unknown_spec_is_rejected(self):
        with self.assertRaises(ValueError):
            make().apply_plan("PLAN-1", 1, plan(spec="NOPE"))

    def test_planned_start_holds_the_vehicle_back(self):
        f = make()
        f.apply_plan("PLAN-1", 1, plan(planned_start="2026-11-16T10:10:00+09:00"))  # 시작 10분 뒤
        out = run_until(f, lambda f, o: any(isinstance(e, BodyRegistered) for e in o))
        reg = [e for e in out if isinstance(e, BodyRegistered)][0]
        self.assertGreaterEqual(reg.t, 600)

    def test_priority_goes_first(self):
        f = make()
        f.apply_plan("PLAN-1", 1, plan(spec="CARGO", seq=1) + plan(spec="WAV", seq=2, priority=5))
        out = run_until(f, lambda f, o: sum(isinstance(e, BodyRegistered) for e in o) == 2)
        self.assertEqual(["WAV", "CARGO"], [e.spec for e in out if isinstance(e, BodyRegistered)])


class MainLineTest(unittest.TestCase):
    def test_each_zone_arrive_start_end_with_the_cycle_from_master_data(self):
        f = make()
        f.apply_plan("PLAN-1", 1, plan())
        out = run_until(f, lambda f, o: any(isinstance(e, Step) and e.step_id == "BF" for e in o))
        s = steps(out, "PV5-261116-0001")
        self.assertEqual([(1, "M1", "ARRIVE", None), (1, "M1", "START", None), (125, "M1", "END", None)], s[:3])
        self.assertEqual([(125, "M2", "ARRIVE", None), (125, "M2", "START", None), (249, "M2", "END", None)], s[3:6])
        self.assertEqual((m5 := [x for x in s if x[1] == "M5"])[0][2:], ("ARRIVE", None))
        self.assertEqual(["ARRIVE", "START", "END"], [x[2] for x in m5])
        self.assertEqual(("BF", "ARRIVE"), s[-1][1:3])
        self.assertEqual(1 + 5 * 124, s[-1][0], "M1~M5 각 124초")

    def test_bf_has_arrive_and_end_only_and_waits_for_the_agv(self):
        f = make()
        f.apply_plan("PLAN-1", 1, plan())
        out = run_until(f, lambda f, o: any(isinstance(e, Step) and e.step_id == "BF" for e in o))
        run_until(f, lambda f, o: f.now > 1500)  # AGV 가 안 오면 계속 BF 에서 기다린다
        self.assertTrue(f.occupancy["BF"])
        self.assertTrue(f.agv_picked_up("PV5-261116-0001", 1))
        out += f.drain()
        bf = [e.phase for e in out if isinstance(e, Step) and e.step_id == "BF"]
        self.assertEqual(["ARRIVE", "END"], bf)

    def test_bf_full_blocks_the_main_line(self):
        f = make()
        f.apply_plan("PLAN-1", 1, plan(qty=5))
        out = run_until(f, lambda f, o: any(isinstance(e, LineStatus) and e.state == "BLOCKED" for e in o))
        blocked = [e for e in out if isinstance(e, LineStatus) and e.state == "BLOCKED"][0]
        self.assertEqual("M5", blocked.zone_id)
        bf = [e for e in out if isinstance(e, LineStatus) and e.zone_id == "BF"][-1]
        self.assertEqual((2, 2), (bf.occupied, bf.capacity), "BF 2칸이 다 찼다")
        # AGV 가 한 대 실어 가면 풀린다
        f.agv_picked_up(sorted(f.bodies)[0], 1)
        out = run_until(f, lambda f, o: any(isinstance(e, LineStatus) and e.zone_id == "M5" and e.state == "RUN" for e in o))
        self.assertTrue(out)


class CellAndInspectionTest(unittest.TestCase):
    def to_bf(self, f):
        run_until(f, lambda f, o: any(isinstance(e, Step) and e.step_id == "BF" for e in o))

    def test_cargo_full_route_with_agv_calls(self):
        f = make()
        f.apply_plan("PLAN-1", 1, plan())
        self.to_bf(f)
        body = "PV5-261116-0001"
        self.assertTrue(f.agv_picked_up(body, 1))
        f.drain()
        self.assertTrue(f.agv_delivered(body, "S2"))
        out = f.drain() + run_until(f, lambda f, o: any(isinstance(e, Step) and e.step_id == "S2" and e.phase == "END" for e in o))
        s2 = steps(out, body)
        self.assertEqual(["ARRIVE", "START", "END"], [x[2] for x in s2])
        self.assertEqual("OK", s2[-1][3])
        self.assertEqual(220, s2[-1][0] - s2[0][0], "S2 cycle_sec 220")
        # 끝난 차는 AGV 가 실어 갈 때까지 셀에 있다
        run_until(f, lambda f, o: f.now > 1000)  # 끝난 차는 AGV 가 올 때까지 셀에 그대로 있다
        self.assertTrue(any(b.zone == "S2" for b in f.bodies.values()))
        self.assertTrue(f.agv_picked_up(body, 2))
        f.drain()
        self.assertTrue(f.agv_delivered(body, "Q1"))
        out = run_until(f, lambda f, o: f.produced == 1)
        zones = [(x[1], x[2]) for x in steps(out, body)]
        self.assertEqual([("Q1", "ARRIVE"), ("Q1", "START"), ("Q1", "END"), ("Q2", "ARRIVE"), ("Q2", "START"),
                          ("Q2", "END"), ("Q3", "ARRIVE"), ("Q3", "START"), ("Q3", "END"), ("OUT", "ARRIVE"),
                          ("OUT", "END")], zones)

    def test_chassis_goes_from_bf_straight_to_q1(self):
        f = make()
        f.apply_plan("PLAN-1", 1, plan(spec="CHASSIS"))
        self.to_bf(f)
        body = "PV5-261116-0001"
        f.agv_picked_up(body, 1)
        self.assertTrue(f.agv_delivered(body, "Q1"))
        out = run_until(f, lambda f, o: f.produced == 1)
        self.assertFalse([x for x in steps(out, body) if x[1].startswith("S")], "셀 단계 없음")

    def test_s4_takes_the_cycle_of_the_default_cell_of_the_spec(self):
        f = make()
        f.apply_plan("PLAN-1", 1, plan(spec="CARGO"))
        self.to_bf(f)
        body = "PV5-261116-0001"
        f.agv_picked_up(body, 1)
        f.agv_delivered(body, "S4")
        out = run_until(f, lambda f, o: any(isinstance(e, Step) and e.step_id == "S4" and e.phase == "END" for e in o))
        s4 = steps(out, body)
        self.assertEqual(220, s4[-1][0] - s4[0][0], "S4 는 카고의 기본 셀(S2) 220초")

    def test_ng_repeats_start_and_end_without_arrive_and_gives_the_ng_code(self):
        f = make(rng=ScriptedRandom([0.0]))  # 처음 판정(셀)만 NG
        f.ng_rate = 0.5
        f.apply_plan("PLAN-1", 1, plan())
        self.to_bf(f)
        body = "PV5-261116-0001"
        f.agv_picked_up(body, 1)
        f.agv_delivered(body, "S2")
        out = run_until(f, lambda f, o: sum(1 for e in o if isinstance(e, Step) and e.step_id == "S2" and e.phase == "END") == 2)
        s2 = [(x[2], x[3]) for x in steps(out, body) if x[1] == "S2"]
        self.assertEqual([("ARRIVE", None), ("START", None), ("END", "NG"), ("START", None), ("END", "OK")], s2,
                         "재작업은 ARRIVE 없이 START → END 만 다시")
        ng = [e for e in out if isinstance(e, Step) and e.result == "NG"][0]
        self.assertEqual("NG01", ng.ng_code)
        judgments = [e for e in out if isinstance(e, EquipEvent) and e.event_type == "JUDGMENT"]
        self.assertEqual(["S2-EQ2", "S2-EQ2"], [j.equip_id for j in judgments], "② 체결·시험 설비가 판정")
        self.assertEqual(["NG", "OK"], [j.result for j in judgments])

    def test_kit_is_counted_at_cell_start_and_does_not_stop_production_at_zero(self):
        f = make()
        f.stock[("S2", "KIT-S2")] = 0
        f.apply_plan("PLAN-1", 1, plan())
        self.to_bf(f)
        body = "PV5-261116-0001"
        f.agv_picked_up(body, 1)
        f.agv_delivered(body, "S2")
        out = f.drain() + run_until(f, lambda f, o: any(isinstance(e, Step) and e.step_id == "S2" and e.phase == "END" for e in o))
        kit = [e for e in out if isinstance(e, EquipEvent) and e.event_type == "KIT_CONSUMED"]
        self.assertEqual(1, len(kit))
        self.assertEqual(("S2-EQ1", "KIT-S2", -1), (kit[0].equip_id, kit[0].kit_code, kit[0].stock))

    def test_a_body_delivered_to_an_occupied_zone_waits_at_the_entrance_and_is_not_lost(self):
        """통합 시험에서 나온 일: 두 번째 구간이 겹쳐 Q1 이 차 있는데 AGV 가 내려 버렸다."""
        f = make()
        f.apply_plan("PLAN-1", 1, plan(qty=2, spec="CHASSIS"))
        run_until(f, lambda f, o: len(f.occupancy.get("BF", [])) == 2)
        a, b = sorted(f.bodies)
        f.agv_picked_up(a, 1)
        f.agv_picked_up(b, 1)
        f.drain()
        self.assertTrue(f.agv_delivered(a, "Q1"))
        self.assertTrue(f.agv_delivered(b, "Q1"), "자리가 없어도 거절하지 않고 입구에서 기다린다")
        self.assertEqual([a], [x.body_no for x in f.occupancy["Q1"]])
        out = run_until(f, lambda f, o: f.produced == 2)
        order = [e.body_no for e in out if isinstance(e, Step) and e.step_id == "OUT" and e.phase == "END"]
        self.assertEqual([a, b], order, "먼저 내린 차가 먼저, 기다린 차가 뒤따라 끝까지 간다")

    def test_unknown_body_or_wrong_state_is_ignored(self):
        f = make()
        self.assertFalse(f.agv_picked_up("PV5-000000-0000", 1))
        self.assertFalse(f.agv_delivered("PV5-000000-0000", "S2"))


class DeterminismTest(unittest.TestCase):
    def run_once(self, seed):
        f = make(seed=seed, ng_rate=0.3)
        f.apply_plan("PLAN-1", 1, plan(qty=2))
        out = run_until(f, lambda f, o: f.now > 900)
        return [(round(e.t), type(e).__name__, getattr(e, "step_id", None), getattr(e, "result", None)) for e in out]

    def test_same_seed_same_result(self):
        self.assertEqual(self.run_once(7), self.run_once(7))


if __name__ == "__main__":
    unittest.main()
