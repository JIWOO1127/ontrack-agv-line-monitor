import json
import re
import unittest
from datetime import datetime, timezone
from pathlib import Path

from agv.helpers import join, shortest_path, vda_order
from agv.node import AgvNode, FMS_TASK_TOPIC
from agv.vehicle import AgvVehicle
from common import masterdata

M = masterdata.load()
SPEC = {a.agv_id: a for a in M.agvs}["AGV-B01"]
FIXTURE = Path(__file__).resolve().parents[2] / "docs" / "design" / "fixtures" / "agv-state.json"
ORDER_TOPIC = "uagv/v2/ontrack/AGV-B01/order"


def make_node(dwell=5.0):
    fixed = datetime(2026, 11, 16, 1, 15, 30, 123456, tzinfo=timezone.utc)
    return AgvNode(AgvVehicle(SPEC, M, dwell_sec=dwell), now_fn=lambda: fixed)


def cargo_order(order_id="T-1"):
    path = join(shortest_path(M, "D_WB", "D_BF"), shortest_path(M, "D_BF", "D_S2"))
    return json.dumps(vda_order("AGV-B01", order_id, path))


def states_of(messages):
    return [json.loads(m[1]) for m in messages if m[0].endswith("/state")]


class NodeMessagesTest(unittest.TestCase):
    def test_state_has_every_field_of_the_contract_fixture(self):
        node = make_node()
        topic, payload, qos, retain = node.state_message()
        fixture = json.loads(FIXTURE.read_text(encoding="utf-8"))
        state = json.loads(payload)
        self.assertEqual("uagv/v2/ontrack/AGV-B01/state", topic)
        self.assertFalse(retain)
        self.assertEqual(set(fixture), set(state))
        for key in ("agvPosition", "velocity", "batteryState", "safetyState"):
            self.assertEqual(set(fixture[key]), set(state[key]), key)
        self.assertEqual("ontrack", state["manufacturer"])
        self.assertEqual("AGV-B01", state["serialNumber"])
        self.assertEqual("2.1.0", state["version"])
        self.assertEqual("plant-east", state["agvPosition"]["mapId"])

    def test_timestamp_is_utc_with_z_and_two_decimals(self):
        state = json.loads(make_node().state_message()[1])
        self.assertEqual("2026-11-16T01:15:30.12Z", state["timestamp"])
        self.assertRegex(state["timestamp"], r"^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}\.\d{2}Z$")

    def test_header_id_grows_by_one_per_state(self):
        node = make_node()
        ids = [json.loads(node.state_message()[1])["headerId"] for _ in range(3)]
        self.assertEqual([1, 2, 3], ids)

    def test_connection_is_retained_online_and_last_will_is_connectionbroken(self):
        node = make_node()
        wtopic, wpayload, _, wretain = node.last_will()  # 실제 순서: 접속 전에 Will 을 만들고, 접속 후 ONLINE 을 낸다
        topic, payload, qos, retain = node.connection_message("ONLINE")
        self.assertEqual(("uagv/v2/ontrack/AGV-B01/connection", 1, True), (topic, qos, retain))
        self.assertEqual("ONLINE", json.loads(payload)["connectionState"])
        self.assertEqual(topic, wtopic)
        self.assertTrue(wretain)
        will = json.loads(wpayload)
        self.assertEqual("CONNECTIONBROKEN", will["connectionState"])
        self.assertEqual("2026-11-16T01:15:30.12Z", will["timestamp"], "1970 이 아니라 접속 시각")
        self.assertEqual(json.loads(payload)["headerId"] + 1, will["headerId"])

    def test_last_will_is_rebuilt_with_the_time_of_each_connect(self):
        times = iter([datetime(2026, 11, 16, 1, 0, 0, tzinfo=timezone.utc),
                      datetime(2026, 11, 16, 1, 5, 0, tzinfo=timezone.utc)])
        node = AgvNode(AgvVehicle(SPEC, M), now_fn=lambda: next(times))
        first = json.loads(node.last_will()[1])["timestamp"]
        second = json.loads(node.last_will()[1])["timestamp"]
        self.assertEqual(("2026-11-16T01:00:00.00Z", "2026-11-16T01:05:00.00Z"), (first, second))

    def test_state_is_published_every_second_and_not_before(self):
        node = make_node()
        node.tick(0.1)  # 처음 한 번은 바뀐 것(dirty)으로 나간다
        sent = 0
        for _ in range(30):
            sent += len(node.tick(0.1))
        self.assertEqual(3, sent)

    def test_accepting_an_order_publishes_state_at_once(self):
        node = make_node()
        node.tick(0.1)
        out = node.on_message(ORDER_TOPIC, cargo_order("T-1"))
        s = states_of(out)[0]
        self.assertEqual("T-1", s["orderId"])
        self.assertEqual("D_WB", s["lastNodeId"])
        self.assertGreater(len(s["nodeStates"]), 0)
        self.assertGreater(len(s["edgeStates"]), 0)
        self.assertEqual("D_WB->V_CB2", s["edgeStates"][0]["edgeId"])

    def test_order_for_another_agv_is_ignored(self):
        node = make_node()
        node.tick(0.1)
        other = json.loads(cargo_order())
        other["serialNumber"] = "AGV-B02"
        self.assertEqual([], node.on_message(ORDER_TOPIC, json.dumps(other)))
        self.assertEqual("", node.v.order_id)

    def test_garbage_order_is_reported_as_an_error_and_ignored(self):
        node = make_node()
        node.tick(0.1)
        s = states_of(node.on_message(ORDER_TOPIC, "{not json"))[0]
        self.assertEqual("orderError", s["errors"][0]["errorType"])
        self.assertEqual("", s["orderId"])

    def test_duplicate_order_makes_one_run(self):
        node = make_node()
        node.tick(0.1)
        node.on_message(ORDER_TOPIC, cargo_order("T-9"))
        for _ in range(30):
            node.tick(0.1)
        node.on_message(ORDER_TOPIC, cargo_order("T-9"))
        self.assertEqual("T-9", node.v.order_id)
        self.assertEqual([], node.v.errors)

    def test_fms_task_message_tells_the_body_number_for_loads(self):
        node = make_node(dwell=1.0)
        node.tick(0.1)
        node.on_message(FMS_TASK_TOPIC, json.dumps({"task_id": "T-7", "body_no": "PV5-261116-0001"}))
        node.on_message(ORDER_TOPIC, cargo_order("T-7"))
        seen = set()
        for _ in range(1500):
            for s in states_of(node.tick(0.1)):
                for load in s["loads"]:
                    seen.add(load["loadId"])
        self.assertEqual({"PV5-261116-0001"}, seen)

    def test_instant_actions_pause_resume_and_cancel(self):
        node = make_node()
        node.tick(0.1)
        node.on_message(ORDER_TOPIC, cargo_order("T-8"))
        topic = "uagv/v2/ontrack/AGV-B01/instantActions"
        s = states_of(node.on_message(topic, json.dumps({"actions": [{"actionId": "pause", "actionType": "startPause"}]})))[0]
        self.assertTrue(s["paused"])
        s = states_of(node.on_message(topic, json.dumps({"actions": [{"actionId": "resume", "actionType": "stopPause"}]})))[0]
        self.assertFalse(s["paused"])
        s = states_of(node.on_message(topic, json.dumps({"actions": [{"actionId": "cancel", "actionType": "cancelOrder"}]})))[0]
        self.assertEqual("T-8", s["orderId"])


class WorkingSignalTest(unittest.TestCase):
    """M9 는 '작업 중'을 nodeStates·edgeStates 로 본다: 필드는 늘 있고, 일이 없으면 빈 배열이다."""

    def test_states_are_always_lists_and_empty_when_idle_or_finished_but_not_while_working(self):
        node = make_node(dwell=1.0)
        seen = {"idle": None, "working": False, "finished": None}
        s = json.loads(node.state_message()[1])
        seen["idle"] = (s["nodeStates"], s["edgeStates"])
        node.on_message(ORDER_TOPIC, cargo_order("T-W"))
        for _ in range(3000):
            for s in states_of(node.tick(0.1)):
                self.assertIsInstance(s["nodeStates"], list)
                self.assertIsInstance(s["edgeStates"], list)
                if s["orderId"] == "T-W" and (s["nodeStates"] or s["edgeStates"]):
                    seen["working"] = True
                    last_working = s
                seen["finished"] = (s["orderId"], s["nodeStates"], s["edgeStates"])
        self.assertEqual(([], []), seen["idle"])
        self.assertTrue(seen["working"])
        self.assertEqual(("T-W", [], []), seen["finished"], "끝나면 orderId 는 남고 두 배열은 비어 있다")
        self.assertEqual("D_S2", last_working["nodeStates"][-1]["nodeId"])


class FmsProgress:
    """FMS(TaskBoard.onAgvProgress)와 같은 규칙. 보고 한 번에 한 단계만 올린다."""

    def __init__(self, order_id, src_node, dst_node):
        self.order_id, self.src, self.dst = order_id, src_node, dst_node
        self.status = "ASSIGNED"
        self.history = ["ASSIGNED"]

    def report(self, s):
        if s["orderId"] != self.order_id:
            return
        driving, last = s["driving"], s["lastNodeId"]
        finished = not s["nodeStates"] and not s["edgeStates"] and all(
            a.get("actionStatus") == "FINISHED" for a in s["actionStates"])
        nxt = None
        if self.status == "ASSIGNED":
            nxt = "TO_PICKUP"
        elif self.status == "TO_PICKUP" and not driving and last == self.src:
            nxt = "LOADING"
        elif self.status == "LOADING" and driving:
            nxt = "TO_DROPOFF"
        elif self.status == "TO_DROPOFF" and not driving and last == self.dst:
            nxt = "UNLOADING"
        elif self.status == "UNLOADING" and finished and not driving and last == self.dst:
            nxt = "COMPLETED"
        if nxt:
            self.status = nxt
            self.history.append(nxt)


class FmsCompatibilityTest(unittest.TestCase):
    def test_every_state_report_walks_fms_task_to_completed(self):
        node = make_node(dwell=3.0)
        fms = FmsProgress("T-100", "D_BF", "D_S2")
        node.tick(0.1)
        for m in states_of(node.on_message(ORDER_TOPIC, cargo_order("T-100"))):
            fms.report(m)
        for _ in range(4000):
            for m in states_of(node.tick(0.1)):
                fms.report(m)
            if fms.status == "COMPLETED":
                break
        self.assertEqual(
            ["ASSIGNED", "TO_PICKUP", "LOADING", "TO_DROPOFF", "UNLOADING", "COMPLETED"], fms.history)

    def test_order_id_is_still_in_state_after_completion(self):
        node = make_node(dwell=1.0)
        node.tick(0.1)
        node.on_message(ORDER_TOPIC, cargo_order("T-101"))
        last = None
        for _ in range(3000):
            for m in states_of(node.tick(0.1)):
                last = m
        self.assertEqual("T-101", last["orderId"])
        self.assertEqual(([], [], False, "D_S2"),
                         (last["nodeStates"], last["edgeStates"], last["driving"], last["lastNodeId"]))

    def test_leg_two_after_leg_one_starts_loading_at_the_cell(self):
        """leg 1 이 D_S2 에서 끝난 AGV 가 D_S2 → D_Q1 order 를 받으면 먼저 싣는다(정지)."""
        node = make_node(dwell=2.0)
        node.tick(0.1)
        node.on_message(ORDER_TOPIC, cargo_order("T-L1"))
        for _ in range(3000):
            node.tick(0.1)
        leg2 = json.dumps(vda_order("AGV-B01", "T-L2", shortest_path(M, "D_S2", "D_Q1")))
        fms = FmsProgress("T-L2", "D_S2", "D_Q1")
        for m in states_of(node.on_message(ORDER_TOPIC, leg2)):
            fms.report(m)
        for _ in range(3000):
            for m in states_of(node.tick(0.1)):
                fms.report(m)
        self.assertEqual(
            ["ASSIGNED", "TO_PICKUP", "LOADING", "TO_DROPOFF", "UNLOADING", "COMPLETED"], fms.history)


if __name__ == "__main__":
    unittest.main()
