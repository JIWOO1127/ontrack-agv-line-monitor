import json
import unittest
from datetime import timedelta

from production.factory import Factory
from production.node import ProductionNode
from production.test_faults import M, START, cell_with_body, plan
from production.events import Step, EquipEvent

PLC = "ontrack/v1/equip/S1-PLC1/status"
INV = "ontrack/v1/equip/Q-CV1/status"


def message(eq="S1-PLC1", state="STOP", mid="one"):
    return json.dumps({"msg_id": mid, "ts": START.isoformat(), "equip_id": eq,
                       "state": state, "alarm_code": None, "current_body_no": None})


def at_s1():
    f = Factory(M, START)
    f.apply_plan("P", 1, plan(spec="PASSENGER"))
    f.tick(621)
    f.agv_picked_up("PV5-261116-0001", 1)
    f.agv_delivered("PV5-261116-0001", "S1")
    f.drain()
    return f


class EquipmentInputTest(unittest.TestCase):
    def test_s1_stop_freezes_only_s1_and_recovery_keeps_remaining_time(self):
        f = at_s1()
        body = f.bodies["PV5-261116-0001"]
        f.tick(30)
        remaining = body.left
        f.set_equipment_input("S1-PLC1", "STOP")
        f.tick(100)
        self.assertEqual(remaining, body.left)
        self.assertFalse(any(isinstance(e, Step) and e.phase == "END" for e in f.drain()))
        f.set_equipment_input("S1-PLC1", "RUN")
        f.tick(remaining)
        self.assertEqual("READY", body.state)
        self.assertFalse(any(isinstance(e, EquipEvent) and e.equip_id == "S1-PLC1" for e in f.drain()))

    def test_arrival_during_fault_waits_without_start_or_kit_consumption(self):
        f = Factory(M, START)
        f.set_equipment_input("S1-PLC1", "FAULT")
        f.apply_plan("P", 1, plan(spec="PASSENGER"))
        f.tick(621)
        f.agv_picked_up("PV5-261116-0001", 1)
        before = dict(f.stock)
        f.drain()
        f.agv_delivered("PV5-261116-0001", "S1")
        f.tick(100)
        out = f.drain()
        self.assertTrue(any(isinstance(e, Step) and e.phase == "ARRIVE" for e in out))
        self.assertFalse(any(isinstance(e, Step) and e.phase == "START" for e in out))
        self.assertEqual(before, f.stock)
        f.set_equipment_input("S1-PLC1", "IDLE")
        f.tick(1)
        self.assertTrue(any(isinstance(e, Step) and e.phase == "START" for e in f.drain()))

    def test_inverter_freezes_inspection_movement_but_not_cell(self):
        f = cell_with_body()
        f.apply_plan("Q", 1, plan(spec="CHASSIS"))
        f.tick(621)
        body = next(b for b in f.bodies.values() if b.spec == "CHASSIS")
        f.agv_picked_up(body.body_no, 1)
        f.agv_delivered(body.body_no, "Q1")
        f.set_equipment_input("Q-CV1", "STOP")
        before = body.left
        f.tick(500)
        self.assertEqual("Q1", body.zone)
        self.assertEqual(before, body.left)
        f.set_equipment_input("Q-CV1", "RUN")
        f.tick(372)
        self.assertEqual(1, f.produced)
        self.assertEqual("READY", next(b for b in f.bodies.values() if b.spec == "CARGO").state)

    def test_input_topics_freshness_duplicate_and_recovery_use_wall_clock(self):
        f = at_s1()
        clock = [0.0]
        node = ProductionNode(f, now_fn=lambda: START, monotonic_fn=lambda: clock[0])
        self.assertIn(PLC, node.subscriptions)
        self.assertIn(INV, node.subscriptions)
        node.on_message(PLC, message(state="RUN"))
        node.advance(1, 1)
        before = f.bodies["PV5-261116-0001"].left
        clock[0] = 5.0
        node.advance(100, 1)  # 배속/가상시간이 신선도 기준이 아니다.
        self.assertEqual(before, f.bodies["PV5-261116-0001"].left)
        node.on_message(PLC, message(state="RUN"))  # 같은 msg_id는 stale을 복구하지 못함
        node.advance(1, 1)
        self.assertEqual(before, f.bodies["PV5-261116-0001"].left)
        node.on_message(PLC, message(state="RUN", mid="fresh"))
        node.advance(1, 1)
        self.assertLess(f.bodies["PV5-261116-0001"].left, before)

    def test_never_seen_is_standalone_but_bad_input_is_not_running(self):
        f = at_s1()
        node = ProductionNode(f)
        before = f.bodies["PV5-261116-0001"].left
        node.advance(1, 1)
        self.assertLess(f.bodies["PV5-261116-0001"].left, before)
        node.on_message(PLC, message(state="UNKNOWN"))
        before = f.bodies["PV5-261116-0001"].left
        node.advance(10, 1)
        self.assertEqual(before, f.bodies["PV5-261116-0001"].left)
        self.assertTrue(node.ignored)

    def test_old_retained_and_out_of_order_status_cannot_restart_stopped_cell(self):
        clock = [0.0]
        f = at_s1()
        node = ProductionNode(f, now_fn=lambda: START + timedelta(seconds=10), monotonic_fn=lambda: clock[0])
        node.on_message(PLC, message(state="RUN"), retained=True)
        before = f.bodies["PV5-261116-0001"].left
        node.advance(1, 1)
        self.assertEqual(before, f.bodies["PV5-261116-0001"].left)
        stop = json.loads(message(state="STOP", mid="stop"))
        stop["ts"] = (START + timedelta(seconds=10)).isoformat()
        node.on_message(PLC, json.dumps(stop))
        node.on_message(PLC, message(state="RUN", mid="late"))
        node.advance(1, 1)
        self.assertEqual(before, f.bodies["PV5-261116-0001"].left)

    def test_invalid_root_payload_does_not_crash(self):
        node = ProductionNode(Factory(M, START))
        for payload in ("[]", "null", "4"):
            node.on_message(PLC, payload)
        self.assertEqual(3, len(node.ignored))

    def test_required_equipment_waits_for_first_valid_state_without_consuming_kit(self):
        for spec, zone, equip, topic, running in (
                ("PASSENGER", "S1", "S1-PLC1", PLC, "IDLE"),
                ("CHASSIS", "Q1", "Q-CV1", INV, "RUN")):
            with self.subTest(equip=equip):
                f = Factory(M, START)
                node = ProductionNode(f, now_fn=lambda: START, require_equipment=True)
                f.apply_plan("P", 1, plan(spec=spec))
                node.advance(621, 1)
                body = f.bodies["PV5-261116-0001"]
                f.agv_picked_up(body.body_no, 1)
                before = dict(f.stock)
                f.agv_delivered(body.body_no, zone)
                events = node.advance(200, 1)
                self.assertEqual("WAIT_EQUIPMENT", body.state)
                self.assertEqual(before, f.stock)
                self.assertFalse(any(isinstance(e, Step) and e.phase == "START" for e in events))
                node.on_message(topic, message(eq=equip, state="STOP", mid="stop"))
                node.advance(1, 1)
                self.assertEqual("WAIT_EQUIPMENT", body.state)
                node.on_message(topic, message(eq=equip, state=running, mid="ready"))
                events = node.advance(1, 1)
                self.assertEqual("PROCESSING", body.state)
                self.assertTrue(any(isinstance(e, Step) and e.phase == "START" for e in events))
                other = "Q-CV1" if equip == "S1-PLC1" else "S1-PLC1"
                self.assertIsNone(f.equipment_inputs[other])

    def test_required_equipment_old_retained_cannot_release_initial_wait(self):
        f = at_s1()
        node = ProductionNode(f, now_fn=lambda: START + timedelta(seconds=10), require_equipment=True)
        body = f.bodies["PV5-261116-0001"]
        before = body.left
        node.on_message(PLC, message(state="RUN"), retained=True)
        node.advance(1, 1)
        self.assertEqual(before, body.left)
        self.assertIsNone(f.equipment_inputs["S1-PLC1"])
