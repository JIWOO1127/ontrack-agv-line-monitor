"""실물 PLC/인버터는 생산 시뮬레이터의 가상 출력 대상이 아니다."""
import json
import unittest

from production import options
from production.factory import Factory
from production.node import ProductionNode
from production.test_faults import M, START
from production.test_simulator_boundary import at_process

PHYSICAL = {"S1-PLC1", "Q-CV1"}


def equipment_ids(messages):
    return {json.loads(payload)["equip_id"] for _, payload, *_ in messages
            if "equip_id" in json.loads(payload)}


class PhysicalOutputTest(unittest.TestCase):
    def test_initial_and_periodic_mqtt_never_emit_physical_equipment(self):
        node = ProductionNode(Factory(M, START))
        initial = node.initial_messages()
        periodic = node.tick(1, 1)
        for messages in (initial, periodic):
            self.assertTrue(PHYSICAL.isdisjoint(equipment_ids(messages)))
            self.assertIn("S1-EQ1", equipment_ids(messages))
            self.assertIn("S1-EQ2", equipment_ids(messages))
            self.assertTrue(any(t == "ontrack/v1/line/BF/status" for t, *_ in messages))

    def test_s1_working_and_completed_mqtt_keep_virtual_equipment_only(self):
        node = at_process("PASSENGER", "ST-S1-N")
        initial = node.initial_messages()
        s1 = {json.loads(p)["equip_id"]: json.loads(p) for t, p, *_ in initial
              if t in {"ontrack/v1/equip/S1-EQ1/status", "ontrack/v1/equip/S1-EQ2/status"}}
        self.assertEqual({"S1-EQ1", "S1-EQ2"}, set(s1))
        self.assertTrue(all(p["state"] == "RUN" and p["current_body_no"] for p in s1.values()))
        completed = node.tick(400, 400)
        self.assertTrue(PHYSICAL.isdisjoint(equipment_ids(initial + completed)))
        self.assertTrue(any(json.loads(p).get("event_type") == "STEP" and
                            json.loads(p).get("step_id") == "S1" and
                            json.loads(p).get("phase") == "END" for _, p, *_ in completed))

    def test_core_never_generates_physical_snapshots_or_status_events(self):
        f = Factory(M, START)
        f.inject_fault("S2-EQ1")
        f.recover("S2-EQ1")
        f.tick(1)
        rows = f.observation_snapshot()["equipments"]
        self.assertTrue(PHYSICAL.isdisjoint(row["equip_id"] for row in rows))
        self.assertTrue(PHYSICAL.isdisjoint(e.equip_id for e in f.status_snapshot() if hasattr(e, "equip_id")))
        self.assertTrue(PHYSICAL.isdisjoint(e.equip_id for e in f.drain() if hasattr(e, "equip_id")))
        self.assertIn("S1-PLC1", {eq for values in M.equipment_by_zone.values() for eq, _ in values})
        self.assertIn("Q-CV1", {eq for values in M.equipment_by_zone.values() for eq, _ in values})

    def test_physical_fault_injection_is_rejected_before_fake_events(self):
        for equip in PHYSICAL:
            with self.subTest(equip=equip):
                f = Factory(M, START)
                with self.assertRaises(ValueError):
                    f.inject_fault(equip)
                with self.assertRaises(ValueError):
                    options.schedule(f, faults=[(equip, 1, 10)])
                self.assertEqual({}, f.faults)
                self.assertFalse(any(hasattr(e, "equip_id") and e.equip_id == equip for e in f.drain()))
