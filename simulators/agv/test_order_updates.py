import json
import unittest

from agv.test_node import make_node, cargo_order, states_of, ORDER_TOPIC, M
from agv.test_instant_actions import action, result
from agv.helpers import shortest_path, vda_order


def order(node, oid, update, path=None, offset=0):
    data = vda_order(node.agv_id, oid, path or shortest_path(M, node.v.node, "D_S2"))
    data["orderUpdateId"] = update
    for item in data["nodes"] + data["edges"]:
        item["sequenceId"] += offset
    return states_of(node.on_message(ORDER_TOPIC, json.dumps(data)))[0]


class OrderUpdateTest(unittest.TestCase):
    def cancelled(self, moving=False):
        n = make_node()
        n.on_message(ORDER_TOPIC, cargo_order("TASK"))
        if moving:
            n.tick(0.5)
        action(n, "cancelOrder", "cancel")
        for _ in range(100):
            state = states_of(n.tick(1))[0]
            if result(state, "cancel")["actionStatus"] == "FINISHED":
                return n, state
        self.fail("취소 미완료")

    def test_cancelled_order_accepts_higher_update_and_reports_identity(self):
        n, cancelled = self.cancelled()
        s = order(n, "TASK", 1, offset=cancelled["lastNodeSequenceId"])
        self.assertEqual(("TASK", 1), (s["orderId"], s["orderUpdateId"]))
        self.assertTrue(s["nodeStates"])
        self.assertEqual([], s["actionStates"])
        n.tick(0.5)
        progress = n.v.progress
        order(n, "TASK", 1)
        self.assertEqual(progress, n.v.progress, "중복 주문은 경로 진행을 초기화하지 않는다")
        s = order(n, "TASK", 0)
        self.assertEqual(1, s["orderUpdateId"])
        self.assertEqual("orderUpdateError", s["errors"][0]["errorType"])

    def test_cancelled_sequence_is_continued_and_not_reset(self):
        n, cancelled = self.cancelled(moving=True)
        self.assertGreater(cancelled["lastNodeSequenceId"], 0)
        bad = order(n, "TASK", 1, offset=0)
        self.assertEqual(0, bad["orderUpdateId"])
        self.assertTrue(bad["errors"])
        s = order(n, "TASK", 1, offset=cancelled["lastNodeSequenceId"])
        self.assertEqual(cancelled["lastNodeSequenceId"], s["lastNodeSequenceId"])
        self.assertEqual(s["lastNodeSequenceId"] + 2, s["nodeStates"][0]["sequenceId"])
        self.assertEqual(s["lastNodeSequenceId"] + 1, s["edgeStates"][0]["sequenceId"])

    def test_higher_update_while_active_or_cancelling_is_rejected(self):
        n = make_node()
        n.on_message(ORDER_TOPIC, cargo_order("TASK"))
        n.tick(0.5)
        s = order(n, "TASK", 1)
        self.assertEqual(0, s["orderUpdateId"])
        action(n, "cancelOrder", "cancel")
        s = order(n, "TASK", 1)
        self.assertEqual(0, s["orderUpdateId"])
        self.assertTrue(n.v.cancel_pending)

    def test_update_id_validation_does_not_mutate_order(self):
        for update in (-1, True, 1.5, "1", None, 2**32):
            with self.subTest(update=update):
                n, _ = self.cancelled()
                s = order(n, "TASK", update)
                self.assertEqual(0, s["orderUpdateId"])
                self.assertFalse(s["nodeStates"])
                self.assertTrue(s["errors"])

    def test_delayed_old_cancel_does_not_cancel_new_attempt(self):
        n, _ = self.cancelled()
        order(n, "TASK", 1)
        s = action(n, "cancelOrder", "cancel")
        self.assertEqual(1, s["orderUpdateId"])
        self.assertTrue(s["nodeStates"])
        action(n, "cancelOrder", "new-cancel")
        n.tick(1)
        s = order(n, "TASK", 2, offset=n.v.sequence_offset + 2*n.v.idx)
        self.assertEqual(2, s["orderUpdateId"])

    def test_new_robot_may_receive_task_with_nonzero_update_but_sequence_zero(self):
        n = make_node()
        s = order(n, "TASK", 3)
        self.assertEqual(3, s["orderUpdateId"])
        self.assertEqual(0, s["lastNodeSequenceId"])

    def test_historical_order_is_not_resurrected_by_delayed_delivery(self):
        n, _ = self.cancelled()
        order(n, "OTHER", 0)
        s = order(n, "TASK", 0)
        self.assertEqual("OTHER", s["orderId"])
        s = order(n, "TASK", 1)
        self.assertEqual("OTHER", s["orderId"])
        self.assertTrue(s["errors"])

    def test_loaded_cancel_retry_keeps_load_and_does_not_repick(self):
        n = make_node(dwell=1)
        n.on_message(ORDER_TOPIC, cargo_order("TASK"))
        for _ in range(3000):
            n.tick(0.1)
            if n.v.loads:
                break
        saved = list(n.v.loads)
        action(n, "cancelOrder", "cancel")
        for _ in range(100):
            s = states_of(n.tick(1))[0]
            if result(s, "cancel")["actionStatus"] == "FINISHED":
                break
        s = order(n, "TASK", 1, offset=s["lastNodeSequenceId"])
        self.assertEqual(1, s["orderUpdateId"])
        self.assertEqual(saved, n.v.loads)
        self.assertNotEqual("pick", n.v.dwell_kind)
        s = order(n, "OTHER", 0)
        self.assertEqual("TASK", s["orderId"])

    def test_malformed_sequence_and_nodes_are_rejected_without_crashing(self):
        for nodes in (None, {}, [None], [{"nodeId":"D_WB","sequenceId":True}],
                      [{"nodeId":"D_WB","sequenceId":0},{"nodeId":"V_CB2","sequenceId":0}]):
            with self.subTest(nodes=nodes):
                n = make_node()
                data=json.loads(cargo_order("TASK"))
                data["nodes"]=nodes
                s=states_of(n.on_message(ORDER_TOPIC,json.dumps(data)))[0]
                self.assertEqual("",s["orderId"])
                self.assertTrue(s["errors"])

    def test_completed_order_continuation_preserves_node_sequence(self):
        n = make_node(dwell=1)
        n.on_message(ORDER_TOPIC, cargo_order("TASK"))
        n.tick(2000)
        done = json.loads(n.state_message()[1])
        self.assertFalse(done["nodeStates"])
        path = shortest_path(M, n.v.node, "D_Q1")
        resumed = order(n, "TASK", 1, path, done["lastNodeSequenceId"])
        self.assertEqual(1, resumed["orderUpdateId"])
        self.assertEqual(done["lastNodeSequenceId"], resumed["lastNodeSequenceId"])
        n.tick(2000)
        finished = json.loads(n.state_message()[1])
        self.assertEqual(done["lastNodeSequenceId"] + 2*(len(path)-1), finished["lastNodeSequenceId"])
        self.assertEqual(([], []), (finished["nodeStates"], finished["edgeStates"]))

    def test_new_task_requires_zero_sequence_and_correct_start_node(self):
        n, cancelled = self.cancelled(moving=True)
        rejected = order(n, "NEW", 0, offset=cancelled["lastNodeSequenceId"])
        self.assertEqual("TASK", rejected["orderId"])
        wrong = order(n, "TASK", 1, shortest_path(M, "D_WB", "D_S2"), cancelled["lastNodeSequenceId"])
        self.assertEqual(0, wrong["orderUpdateId"])
        accepted = order(n, "NEW", 0, offset=0)
        self.assertEqual("NEW", accepted["orderId"])
