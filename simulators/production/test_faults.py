import unittest
from datetime import datetime, timezone

from common import masterdata
from production.contract import to_message
from production.events import EquipEvent, EquipStatus, LineStatus, Step
from production.factory import Factory

M = masterdata.load()
START = datetime(2026, 11, 16, 1, 0, 0, tzinfo=timezone.utc)


def plan(spec="CARGO", qty=1):
    return [{"seq": 1, "spec": spec, "qty": qty, "planned_start": None, "priority": 0}]


def run_until(f, cond, limit=20000):
    out = []
    for _ in range(limit):
        f.tick(1)
        out += f.drain()
        if cond(f, out):
            return out
    raise AssertionError("조건이 오지 않았다")


def step_time(out, zone, phase, body="PV5-261116-0001"):
    return next(round(e.t) for e in out if isinstance(e, Step) and e.body_no == body and e.step_id == zone and e.phase == phase)


def cell_with_body(**kw):
    """CARGO 한 대를 S2 에 넣고 START 까지 간 공장."""
    f = Factory(M, START, **kw)
    f.apply_plan("P", 1, plan())
    run_until(f, lambda f, o: any(isinstance(e, Step) and e.step_id == "BF" for e in o))
    f.agv_picked_up("PV5-261116-0001", 1)
    f.agv_delivered("PV5-261116-0001", "S2")
    f.drain()
    return f


class FaultTest(unittest.TestCase):
    def test_fault_pauses_the_cell_and_recovery_resumes_with_the_remaining_time(self):
        f = cell_with_body()
        t0 = f.now
        out = run_until(f, lambda f, o: f.now >= t0 + 100)
        self.assertTrue(f.inject_fault("S2-EQ1", "JAM"))
        out += f.drain()
        down_from = f.now
        out += run_until(f, lambda f, o: f.now >= down_from + 300)  # 300초 고장
        self.assertFalse(any(isinstance(e, Step) and e.step_id == "S2" and e.phase == "END" for e in out), "고장 중에는 끝나지 않는다")
        self.assertTrue(f.recover("S2-EQ1"))
        out += f.drain() + run_until(f, lambda f, o: any(isinstance(e, Step) and e.step_id == "S2" and e.phase == "END" for e in o))
        end = step_time(out, "S2", "END")
        self.assertAlmostEqual(t0 + 220 + 300, end, delta=2, msg="220초 작업 + 고장 300초")

    def test_fault_and_recover_events_and_status(self):
        f = cell_with_body()
        f.inject_fault("S2-EQ1", "JAM")
        ev = f.drain()
        fault = [e for e in ev if isinstance(e, EquipEvent)][0]
        self.assertEqual(("S2-EQ1", "FAULT", "JAM"), (fault.equip_id, fault.event_type, fault.alarm_code))
        st = {e.equip_id: e for e in ev if isinstance(e, EquipStatus)}
        self.assertEqual(("FAULT", "JAM"), (st["S2-EQ1"].state, st["S2-EQ1"].alarm_code))
        self.assertEqual("STOP", st["S2-EQ2"].state, "같은 셀의 다른 설비는 고장 영향으로 정지")
        f.recover("S2-EQ1")
        ev = f.drain()
        self.assertEqual("RECOVER", [e for e in ev if isinstance(e, EquipEvent)][0].event_type)
        self.assertEqual("RUN", {e.equip_id: e for e in ev if isinstance(e, EquipStatus)}["S2-EQ1"].state)

    def test_fault_messages_have_the_contract_fields(self):
        _, status = to_message(EquipStatus(0, "S2-EQ1", "FAULT", "PV5-261116-0001", "JAM"), START)
        self.assertEqual(("FAULT", "JAM", "S2-EQ1"), (status["state"], status["alarm_code"], status["equip_id"]))
        _, fault = to_message(EquipEvent(0, "S2-EQ1", "FAULT", alarm_code="JAM"), START)
        self.assertEqual({"msg_id", "ts", "equip_id", "event_type", "alarm_code"}, set(fault))
        _, recover = to_message(EquipEvent(0, "S2-EQ1", "RECOVER"), START)
        self.assertEqual({"msg_id", "ts", "equip_id", "event_type", "alarm_code"}, set(recover))
        self.assertIsNone(recover["alarm_code"])

    def test_main_line_fault_stops_that_zone_and_the_line_status_says_so(self):
        f = Factory(M, START)
        f.apply_plan("P", 1, plan())
        run_until(f, lambda f, o: f.now >= 130)  # M2 에 들어가 있다
        f.inject_fault("M2-EQ1", "ROBOT")
        out = f.drain()
        stop = [e for e in out if isinstance(e, LineStatus) and e.zone_id == "M2"][0]
        self.assertEqual(("STOP", "설비"), (stop.state, stop.stop_reason))
        t = f.now
        out = run_until(f, lambda f, o: f.now >= t + 400)
        self.assertFalse(any(isinstance(e, Step) and e.step_id == "M2" and e.phase == "END" for e in out))
        f.recover("M2-EQ1")
        out = f.drain()
        self.assertEqual("RUN", [e for e in out if isinstance(e, LineStatus) and e.zone_id == "M2"][0].state)

    def test_every_in_to_bf_zone_reports_a_line_status_so_onTrack_does_not_see_comm_loss(self):
        f = Factory(M, START)
        zones = {e.zone_id for e in f.status_snapshot() if isinstance(e, LineStatus)}
        self.assertEqual({"IN", "M1", "M2", "M3", "M4", "M5", "BF"}, zones)

    def test_in_equipment_fault_stops_the_in_line(self):
        f = Factory(M, START)
        f.inject_fault("IN-EQ1")
        stop = [e for e in f.drain() if isinstance(e, LineStatus) and e.zone_id == "IN"][0]
        self.assertEqual("STOP", stop.state)

    def test_second_fault_on_the_same_equipment_is_ignored_and_unknown_equipment_raises(self):
        f = cell_with_body()
        self.assertTrue(f.inject_fault("S2-EQ1"))
        self.assertFalse(f.inject_fault("S2-EQ1"))
        self.assertEqual(1, sum(1 for e in f.drain() if isinstance(e, EquipEvent)))
        self.assertFalse(f.recover("S2-EQ2"), "고장이 아닌 설비는 복구할 것이 없다")
        with self.assertRaises(ValueError):
            f.inject_fault("NOPE")

    def test_scheduled_fault_and_recovery_run_at_their_times(self):
        f = cell_with_body()
        f.at(f.now + 10, lambda: f.inject_fault("S2-EQ2"))
        f.at(f.now + 50, lambda: f.recover("S2-EQ2"))
        out = run_until(f, lambda f, o: f.now >= 60 + 1000 or any(isinstance(e, EquipEvent) and e.event_type == "RECOVER" for e in o))
        kinds = [(round(e.t - 0), e.event_type) for e in out if isinstance(e, EquipEvent)]
        self.assertEqual(["FAULT", "RECOVER"], [k[1] for k in kinds])
        self.assertAlmostEqual(40, kinds[1][0] - kinds[0][0], delta=1)

    def test_a_faulted_cell_is_seen_as_fault_by_equipment_prefix_like_fms_reads_it(self):
        f = cell_with_body()
        f.inject_fault("S2-EQ2", "NUT")
        status = [e for e in f.drain() if isinstance(e, EquipStatus) and e.state == "FAULT"][0]
        self.assertTrue(status.equip_id.startswith("S2-"), "FMS 는 장비 ID 앞부분으로 셀을 안다")


class ShortageTest(unittest.TestCase):
    def arrive_at_cell(self, f):
        f.apply_plan("P", 1, plan())
        run_until(f, lambda f, o: any(isinstance(e, Step) and e.step_id == "BF" for e in o))
        f.agv_picked_up("PV5-261116-0001", 1)
        f.agv_delivered("PV5-261116-0001", "S2")
        return f.drain()

    def test_without_enforcement_zero_stock_does_not_stop_production(self):
        f = Factory(M, START)
        f.stock[("S2", "KIT-S2")] = 0
        out = self.arrive_at_cell(f)
        self.assertTrue(any(isinstance(e, Step) and e.step_id == "S2" and e.phase == "START" for e in out))

    def test_with_enforcement_a_cell_without_kit_arrives_but_does_not_start(self):
        f = Factory(M, START, enforce_stock=True)
        f.stock[("S2", "KIT-S2")] = 0
        out = self.arrive_at_cell(f)
        self.assertTrue(any(isinstance(e, Step) and e.step_id == "S2" and e.phase == "ARRIVE" for e in out))
        out = run_until(f, lambda f, o: f.now > 2000)
        self.assertFalse(any(isinstance(e, Step) and e.step_id == "S2" and e.phase == "START" for e in out), "키트가 없으면 시작하지 못한다")
        self.assertEqual("WAIT_KIT", f.bodies["PV5-261116-0001"].state)

    def test_supply_lets_the_waiting_cell_start_and_consume_the_kit(self):
        f = Factory(M, START, enforce_stock=True)
        f.stock[("S2", "KIT-S2")] = 0
        self.arrive_at_cell(f)
        run_until(f, lambda f, o: f.now > 1000)
        f.supply_kit("S2", "KIT-S2", 2)
        out = f.drain() + run_until(f, lambda f, o: any(isinstance(e, Step) and e.step_id == "S2" and e.phase == "START" for e in o))
        kit = [e for e in out if isinstance(e, EquipEvent) and e.event_type == "KIT_CONSUMED"]
        self.assertEqual(1, len(kit))
        self.assertEqual(1, kit[0].stock, "2개 공급 - 1개 사용")

    def test_enough_stock_starts_at_once_and_ng_rework_does_not_need_another_kit(self):
        class Rng:
            def __init__(self):
                self.v = [0.0]

            def random(self):
                return self.v.pop(0) if self.v else 0.99

        f = Factory(M, START, enforce_stock=True, ng_rate=0.5, rng=Rng())
        f.stock[("S2", "KIT-S2")] = 1
        f.apply_plan("P", 1, plan())
        run_until(f, lambda f, o: any(isinstance(e, Step) and e.step_id == "BF" for e in o))
        f.agv_picked_up("PV5-261116-0001", 1)
        f.agv_delivered("PV5-261116-0001", "S2")
        out = f.drain() + run_until(f, lambda f, o: sum(1 for e in o if isinstance(e, Step) and e.step_id == "S2" and e.phase == "END") == 2)
        starts = sum(1 for e in out if isinstance(e, Step) and e.step_id == "S2" and e.phase == "START")
        self.assertEqual(2, starts, "NG 재작업은 START 를 다시 하지만 키트는 한 번만 쓴다")
        self.assertEqual(0, f.stock[("S2", "KIT-S2")])

    def test_supply_emits_a_kit_supplied_event_with_the_stock_after_it(self):
        f = Factory(M, START)
        f.stock[("S2", "KIT-S2")] = 2
        f.supply_kit("S2", "KIT-S2", 3)
        ev = [e for e in f.drain() if isinstance(e, EquipEvent)]
        self.assertEqual(1, len(ev))
        self.assertEqual(("S2-EQ1", "KIT_SUPPLIED", "KIT-S2", 3, 5),
                         (ev[0].equip_id, ev[0].event_type, ev[0].kit_code, ev[0].qty, ev[0].stock))

    def test_consume_then_supply_keeps_the_stock_in_step(self):
        f = Factory(M, START)
        f.apply_plan("P", 1, plan())
        run_until(f, lambda f, o: any(isinstance(e, Step) and e.step_id == "BF" for e in o))
        f.agv_picked_up("PV5-261116-0001", 1)
        f.agv_delivered("PV5-261116-0001", "S2")
        f.supply_kit("S2", "KIT-S2", 4)
        kinds = [(e.event_type, e.stock) for e in f.drain() if isinstance(e, EquipEvent)]
        self.assertEqual([("KIT_CONSUMED", 5), ("KIT_SUPPLIED", 9)], kinds, "6개에서 1개 사용 → 5, 4개 보충 → 9")

    def test_scheduled_supply(self):
        f = Factory(M, START, enforce_stock=True)
        f.stock[("S2", "KIT-S2")] = 0
        self.arrive_at_cell(f)
        f.at(f.now + 30, lambda: f.supply_kit("S2", "KIT-S2", 1))
        out = run_until(f, lambda f, o: any(isinstance(e, Step) and e.step_id == "S2" and e.phase == "START" for e in o))
        self.assertTrue(out)


if __name__ == "__main__":
    unittest.main()
