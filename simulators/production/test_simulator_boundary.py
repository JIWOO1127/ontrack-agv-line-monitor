"""11/18 확정: 두 실물 원천의 공정 동결만 수신하고 배차·재배정은 하지 않는다."""
import json
import unittest

from production.events import Step
from production.factory import Factory
from production.node import FMS_TASK_TOPIC, PLAN_TOPIC, ProductionNode
from production.test_faults import M, START
from production.test_node import plan_msg, task_msg

PLC = "ontrack/v1/equip/S1-PLC1/status"
INV = "ontrack/v1/equip/Q-CV1/status"
BODY = "PV5-261116-0001"


def at_process(spec, station):
    node = ProductionNode(Factory(M, START))
    node.on_message(PLAN_TOPIC, plan_msg(spec=spec))
    node.advance(621, 621)
    node.on_message(FMS_TASK_TOPIC, task_msg("T-L1", "TO_DROPOFF", BODY, station))
    node.on_message(FMS_TASK_TOPIC, task_msg("T-L1", "COMPLETED", BODY, station))
    node.f.drain()
    return node


class SimulatorBoundaryTest(unittest.TestCase):
    def test_subscribes_to_plan_fms_and_two_physical_inputs(self):
        node = ProductionNode(Factory(M, START))
        self.assertEqual({PLAN_TOPIC, FMS_TASK_TOPIC, PLC, INV}, set(node.subscriptions))

    def test_malformed_physical_states_cannot_change_s1_or_inspection_output(self):
        for spec, station in (("PASSENGER", "ST-S1-N"), ("CHASSIS", "ST-Q1-IN")):
            for state in ("RUN", "IDLE", "STOP", "FAULT"):
                with self.subTest(spec=spec, state=state):
                    baseline = at_process(spec, station)
                    observed = at_process(spec, station)
                    for topic, equip in ((PLC, "wrong-plc"), (INV, "wrong-inverter")):
                        observed.on_message(topic, json.dumps({"msg_id": "physical", "equip_id": equip,
                                            "state": state, "ts": START.isoformat()}))
                    # 올바른 실물 입력과 달리 잘못된 입력은 공정에 개입하지 않는다.
                    observed.on_message(PLC, "[]")
                    observed.on_message(INV, "not-json")
                    self.assertEqual(baseline.advance(400, 400), observed.advance(400, 400))
                    self.assertEqual(baseline.f.observation_snapshot(), observed.f.observation_snapshot())

    def test_no_hardware_is_required_for_s1_and_inspection_completion(self):
        for spec, station, zone in (("PASSENGER", "ST-S1-N", "S1"), ("CHASSIS", "ST-Q1-IN", "Q1")):
            with self.subTest(zone=zone):
                node = at_process(spec, station)
                events = node.advance(400, 400)
                self.assertTrue(any(isinstance(e, Step) and e.step_id == zone and e.phase == "END"
                                    for e in events))

    def test_waits_for_fms_and_uses_its_destination_without_self_reassignment(self):
        node = ProductionNode(Factory(M, START))
        node.on_message(PLAN_TOPIC, plan_msg(spec="PASSENGER"))
        node.advance(1000, 1000)
        self.assertEqual("BF", node.f.bodies[BODY].zone)
        node.on_message(PLC, json.dumps({"msg_id": "stop", "equip_id": "S1-PLC1", "state": "STOP",
                                         "ts": START.isoformat()}))
        node.advance(500, 500)
        self.assertEqual("BF", node.f.bodies[BODY].zone)
        node.on_message(FMS_TASK_TOPIC, task_msg("T-L1", "TO_DROPOFF", BODY, "ST-S4-N"))
        node.advance(500, 500)
        self.assertEqual("TRANSIT", node.f.bodies[BODY].state)
        node.on_message(FMS_TASK_TOPIC, task_msg("T-L1", "COMPLETED", BODY, "ST-S4-N"))
        self.assertEqual("S4", node.f.bodies[BODY].zone)
        node.advance(500, 500)
        self.assertEqual("READY", node.f.bodies[BODY].state)
        self.assertEqual("S4", node.f.bodies[BODY].zone)
