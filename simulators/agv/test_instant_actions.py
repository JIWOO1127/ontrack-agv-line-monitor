import json
import unittest

from agv.test_node import make_node, cargo_order, states_of, ORDER_TOPIC, M
from agv.helpers import shortest_path, vda_order
from agv.vehicle import Phase


def action(node, kind, aid, **extra):
    msg = {"actions": [{"actionId": aid, "actionType": kind, **extra}]}
    return states_of(node.on_message(node.topic_instant, json.dumps(msg)))[0]


def result(state, aid):
    return next(a for a in state["actionStates"] if a["actionId"] == aid)


class InstantActionTest(unittest.TestCase):
    def test_pause_resume_report_correlated_terminal_result(self):
        n = make_node()
        n.on_message(ORDER_TOPIC, cargo_order())
        s = action(n, "startPause", "pause-1")
        self.assertTrue(s["paused"])
        self.assertEqual("FINISHED", result(s, "pause-1")["actionStatus"])
        s = action(n, "stopPause", "resume-1")
        self.assertFalse(s["paused"])
        self.assertEqual("FINISHED", result(s, "resume-1")["actionStatus"])

    def test_cancel_at_node_preserves_order_id_and_sequence(self):
        n = make_node()
        n.on_message(ORDER_TOPIC, cargo_order("old"))
        s = action(n, "cancelOrder", "cancel-1")
        self.assertEqual("FINISHED", result(s, "cancel-1")["actionStatus"])
        self.assertEqual("old", s["orderId"])
        self.assertEqual([], s["nodeStates"])
        self.assertEqual([], s["edgeStates"])
        self.assertFalse(s["driving"])
        self.assertEqual(s["actionStates"], states_of(n.tick(1))[0]["actionStates"])

    def test_moving_cancel_runs_to_next_node_then_finishes_without_pickup(self):
        n = make_node(dwell=1)
        n.on_message(ORDER_TOPIC, cargo_order("old"))
        n.tick(0.5)
        next_node = n.v.path[n.v.idx + 1]
        s = action(n, "cancelOrder", "cancel-2")
        self.assertEqual("RUNNING", result(s, "cancel-2")["actionStatus"])
        rejected = states_of(n.on_message(ORDER_TOPIC, cargo_order("early")))[0]
        self.assertEqual("old", rejected["orderId"])
        for _ in range(1000):
            states = states_of(n.tick(0.1))
            if states and result(states[0], "cancel-2")["actionStatus"] == "FINISHED":
                s = states[0]
                break
        else:
            self.fail("취소 미완료")
        self.assertEqual(next_node, s["lastNodeId"])
        self.assertEqual(2, s["lastNodeSequenceId"])
        self.assertEqual((M.nodes[next_node].x, M.nodes[next_node].y), (n.v.x, n.v.y))
        self.assertFalse(s["driving"])
        self.assertEqual(([], [], []), (s["nodeStates"], s["edgeStates"], s["loads"]))
        path = shortest_path(M, next_node, "D_BF")
        s = states_of(n.on_message(ORDER_TOPIC, json.dumps(vda_order("AGV-B01", "new", path))))[0]
        self.assertEqual("new", s["orderId"])
        self.assertEqual([], s["actionStates"])
        # 지연된 취소 재전송이 새 order를 취소하면 안 된다.
        action(n, "cancelOrder", "cancel-2")
        self.assertEqual("new", n.v.order_id)
        self.assertNotEqual(Phase.IDLE, n.v.phase)

    def test_cancel_while_loaded_preserves_load_and_stops_dwell(self):
        n = make_node(dwell=5)
        n.on_message(ORDER_TOPIC, cargo_order("loaded"))
        for _ in range(5000):
            n.tick(0.1)
            if n.v.loads:
                break
        self.assertTrue(n.v.loads)
        loads = list(n.v.loads)
        action(n, "cancelOrder", "loaded-cancel")
        for _ in range(1000):
            s = states_of(n.tick(1))[0]
            if result(s, "loaded-cancel")["actionStatus"] == "FINISHED":
                break
        self.assertEqual("FINISHED", result(s, "loaded-cancel")["actionStatus"])
        self.assertEqual(loads, [x["loadId"] for x in s["loads"]])
        self.assertEqual([], s["nodeStates"])

    def test_dwell_cancel_does_not_finish_loading(self):
        n = make_node()
        n.v.node = "D_BF"
        n.v.x, n.v.y = M.nodes["D_BF"].x, M.nodes["D_BF"].y
        n.on_message(ORDER_TOPIC, json.dumps(vda_order("AGV-B01", "pick", shortest_path(M, "D_BF", "D_S2"))))
        s = action(n, "cancelOrder", "dwell-cancel")
        self.assertEqual("FINISHED", result(s, "dwell-cancel")["actionStatus"])
        n.tick(100)
        self.assertEqual([], n.v.loads)

    def test_duplicate_pause_does_not_override_later_resume(self):
        n = make_node()
        action(n, "startPause", "a")
        action(n, "stopPause", "b")
        s = action(n, "startPause", "a")
        self.assertFalse(s["paused"])
        self.assertEqual(1, sum(a["actionId"] == "a" for a in s["actionStates"]))

    def test_cancel_without_order_fails_with_error_reference(self):
        n = make_node()
        s = action(n, "cancelOrder", "idle")
        self.assertEqual("FAILED", result(s, "idle")["actionStatus"])
        self.assertEqual("noOrderToCancel", s["errors"][0]["errorType"])
        self.assertIn({"referenceKey": "actionId", "referenceValue": "idle"}, s["errors"][0]["errorReferences"])

    def test_invalid_inputs_do_not_change_vehicle(self):
        for msg in [{"actions": [None]}, {"actions": {}}, {"actions": [{"actionType": "startPause"}]},
                    {"actions": [{"actionId": [], "actionType": "startPause"}]}]:
            with self.subTest(msg=msg):
                n = make_node()
                n.on_message(n.topic_instant, json.dumps(msg))
                self.assertFalse(n.v.paused)
        n = make_node()
        s = action(n, "unknown", "bad")
        self.assertEqual("FAILED", result(s, "bad")["actionStatus"])
        s = action(n, "startPause", "params", actionParameters=[{"key": "foo", "value": 1}])
        self.assertEqual("FAILED", result(s, "params")["actionStatus"])
        self.assertFalse(n.v.paused)

    def test_wrong_robot_ignored_and_conflicting_id_is_rejected(self):
        n = make_node()
        n.on_message(n.topic_instant, json.dumps({"serialNumber": "AGV-B02", "actions": [
            {"actionId": "other", "actionType": "startPause"}]}))
        self.assertFalse(n.v.paused)
        action(n, "startPause", "same")
        s = action(n, "stopPause", "same")
        self.assertTrue(s["paused"])
        self.assertEqual("startPause", result(s, "same")["actionType"])
        self.assertTrue(s["errors"])

    def test_paused_mid_edge_cancel_waits_until_resumed(self):
        n = make_node()
        n.on_message(ORDER_TOPIC, cargo_order())
        n.tick(1)
        action(n, "startPause", "p")
        s = action(n, "cancelOrder", "c")
        self.assertEqual("RUNNING", result(s, "c")["actionStatus"])
        xy = (n.v.x, n.v.y)
        n.tick(10)
        self.assertEqual(xy, (n.v.x, n.v.y))
        action(n, "stopPause", "r")
        for _ in range(100):
            s = states_of(n.tick(1))[0]
            if result(s, "c")["actionStatus"] == "FINISHED":
                break
        self.assertEqual("FINISHED", result(s, "c")["actionStatus"])

    def test_new_cancel_id_after_cancel_or_completion_fails(self):
        n = make_node()
        n.on_message(ORDER_TOPIC, cargo_order())
        action(n, "cancelOrder", "first")
        s = action(n, "cancelOrder", "second")
        self.assertEqual("FAILED", result(s, "second")["actionStatus"])
        n = make_node(dwell=1)
        n.on_message(ORDER_TOPIC, cargo_order())
        n.tick(2000)
        s = action(n, "cancelOrder", "done")
        self.assertEqual("FAILED", result(s, "done")["actionStatus"])

    def test_duplicate_cancel_pending_does_not_restart_and_stop_at_drop_keeps_load(self):
        n = make_node(dwell=5)
        n.on_message(ORDER_TOPIC, cargo_order())
        n.tick(1)
        action(n, "cancelOrder", "c")
        progress = n.v.progress
        s = action(n, "cancelOrder", "c")
        self.assertEqual(progress, n.v.progress)
        self.assertEqual("RUNNING", result(s, "c")["actionStatus"])
        n = make_node(dwell=5)
        n.on_message(ORDER_TOPIC, cargo_order())
        for _ in range(5000):
            n.tick(0.1)
            if n.v.dwell_kind == "drop":
                break
        self.assertTrue(n.v.loads)
        s = action(n, "cancelOrder", "drop")
        self.assertEqual("FINISHED", result(s, "drop")["actionStatus"])
        self.assertTrue(s["loads"])
        n.tick(100)
        self.assertTrue(n.v.loads)
