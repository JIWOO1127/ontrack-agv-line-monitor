"""T3-18 인계 후 생산 규약 회귀: 라인 정지, 설비 점유, 사양/재현성."""
import unittest

from production.dryrun import StubAgv
from production.events import BodyRegistered, EquipStatus, LineStatus, Step
from production.factory import Factory, MAIN
from production.test_faults import M, START, cell_with_body, plan


class MainLineStopTest(unittest.TestCase):
    def test_fault_freezes_all_main_work_registration_and_transfers(self):
        f = Factory(M, START)
        f.apply_plan("P", 1, plan(qty=8))
        f.tick(300)
        before = {k: (b.zone, b.left, b.state) for k, b in f.bodies.items()}
        takt_left = f.since_register
        f.drain()
        f.inject_fault("M2-EQ1", "JAM")
        statuses = {e.zone_id: e.state for e in f.drain() if isinstance(e, LineStatus)}
        self.assertTrue(all(statuses[z] == "STOP" for z in MAIN))
        f.tick(400)
        self.assertEqual(before, {k: (b.zone, b.left, b.state) for k, b in f.bodies.items()})
        self.assertEqual(takt_left, f.since_register)
        self.assertFalse(any(isinstance(e, (BodyRegistered, Step)) for e in f.drain()))
        f.recover("M2-EQ1")
        self.assertTrue(all(e.state == "RUN" for e in f.drain()
                            if isinstance(e, LineStatus) and e.zone_id in MAIN))
        f.tick(1)
        self.assertTrue(any(b.left < before[k][1] for k, b in f.bodies.items() if k in before))

    def test_ready_vehicle_cannot_transfer_during_main_fault(self):
        f = Factory(M, START)
        f.apply_plan("P", 1, plan())
        f.tick(1)
        body = next(iter(f.bodies.values()))
        body.state, body.left = "READY", 0
        f.inject_fault("M4-EQ1")
        f.tick(10)
        self.assertEqual("M1", body.zone)
        f.recover("M4-EQ1")
        f.tick(1)
        self.assertEqual("M2", body.zone)

    def test_cell_and_inspection_continue_and_last_main_fault_controls_recovery(self):
        f = cell_with_body()
        f.apply_plan("Q", 1, plan(spec="CHASSIS"))
        f.tick(621)
        chassis = next(b for b in f.bodies.values() if b.spec == "CHASSIS")
        f.agv_picked_up(chassis.body_no, 1)
        f.agv_delivered(chassis.body_no, "Q1")
        f.inject_fault("M1-EQ1")
        f.inject_fault("M4-EQ1")
        f.recover("M1-EQ1")
        states = {e.zone_id: e.state for e in f.status_snapshot() if isinstance(e, LineStatus)}
        self.assertTrue(all(states[z] == "STOP" for z in MAIN))
        f.tick(400)
        self.assertEqual(1, f.produced)
        self.assertEqual("READY", next(b for b in f.bodies.values() if b.spec == "CARGO").state)
        f.recover("M4-EQ1")
        states = {e.zone_id: e.state for e in f.status_snapshot() if isinstance(e, LineStatus)}
        self.assertTrue(all(states[z] == "RUN" for z in MAIN))


class EquipmentOccupancyTest(unittest.TestCase):
    def test_fault_stops_peer_without_losing_current_body(self):
        f = cell_with_body()
        f.inject_fault("S2-EQ1", "JAM")
        states = {e.equip_id: e for e in f.drain() if isinstance(e, EquipStatus)}
        self.assertEqual("FAULT", states["S2-EQ1"].state)
        self.assertEqual("STOP", states["S2-EQ2"].state)
        self.assertEqual(states["S2-EQ1"].current_body_no, states["S2-EQ2"].current_body_no)
        self.assertIsNotNone(states["S2-EQ2"].current_body_no)
        self.assertIsNone(states["S2-EQ2"].alarm_code)

    def test_finished_body_stays_visible_until_pickup(self):
        f = cell_with_body()
        f.tick(220)
        states = {e.equip_id: e for e in f.status_snapshot() if isinstance(e, EquipStatus)}
        self.assertEqual("IDLE", states["S2-EQ1"].state)
        self.assertEqual("PV5-261116-0001", states["S2-EQ1"].current_body_no)
        f.agv_picked_up("PV5-261116-0001", 2)
        states = {e.equip_id: e for e in f.status_snapshot() if isinstance(e, EquipStatus)}
        self.assertIsNone(states["S2-EQ1"].current_body_no)

    def test_waiting_for_kit_preserves_body_without_running(self):
        f = Factory(M, START, enforce_stock=True)
        f.stock[("S2", "KIT-S2")] = 0
        f.apply_plan("P", 1, plan())
        f.tick(621)
        f.agv_picked_up("PV5-261116-0001", 1)
        f.agv_delivered("PV5-261116-0001", "S2")
        states = {e.equip_id: e for e in f.status_snapshot() if isinstance(e, EquipStatus)}
        self.assertEqual("IDLE", states["S2-EQ1"].state)
        self.assertEqual("PV5-261116-0001", states["S2-EQ1"].current_body_no)


class FullRouteTest(unittest.TestCase):
    def simulate(self, spec, seed=42, ng_rate=0):
        f = Factory(M, START, seed=seed, ng_rate=ng_rate)
        f.apply_plan("P", 1, plan(spec=spec))
        agv, out = StubAgv(f), []
        for _ in range(20000):
            f.tick(1)
            events = f.drain()
            agv.see(events)
            agv.act()
            out.extend(events + f.drain())
            if f.produced == 1:
                return f, out
        self.fail("출고 시간 초과")

    def test_all_four_specs_complete_and_use_expected_cell(self):
        for spec, cell in [("CARGO", "S2"), ("PASSENGER", "S1"), ("WAV", "S3"), ("CHASSIS", None)]:
            with self.subTest(spec=spec):
                f, events = self.simulate(spec)
                cells = {e.step_id for e in events if isinstance(e, Step) and e.step_id.startswith("S")}
                self.assertEqual({cell} if cell else set(), cells)
                self.assertEqual(1, f.produced)
                self.assertFalse(f.bodies)

    def test_seed_replay_includes_actual_ng_judgments_and_inventory(self):
        a, ea = self.simulate("CARGO", seed=1, ng_rate=0.5)
        b, eb = self.simulate("CARGO", seed=1, ng_rate=0.5)
        self.assertTrue(any(isinstance(e, Step) and e.result == "NG" for e in ea))
        self.assertEqual(ea, eb)
        self.assertEqual(a.stock, b.stock)
        self.assertEqual(a.now, b.now)
