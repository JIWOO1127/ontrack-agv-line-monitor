"""PR #112 리뷰: HARD 취급 order 를 취소한 뒤 FMS 가 이어 보내는 order(새 id 의 HARD drop/pick)로 끝까지 하역하는가."""
import unittest
from agv.helpers import shortest_path, vda_order
from agv.test_extended_orders import cargo, handling, send, state, until
from agv.test_instant_actions import action, result
from agv.test_node import make_node, M


def resume_order(n, oid, dest, before, acts):
    """취소 확인 뒤 같은 orderId·더 높은 update·이어진 sequence 의 재경로(FMS publishResume 와 같은 모양)."""
    order = vda_order(n.agv_id, oid, shortest_path(M, n.v.node, dest))
    order["orderUpdateId"] = 1
    for item in order["nodes"] + order["edges"]:
        item["sequenceId"] += before["lastNodeSequenceId"]
    for index, action_def in acts:
        order["nodes"][index]["actions"] = [action_def]
    return order


class ResumeHandlingTest(unittest.TestCase):
    def cancelled_while_loaded(self, oid):
        n = make_node(dwell=.1)
        send(n, cargo(oid=oid))
        until(n, lambda: bool(n.v.loads) and n.v.progress > .1)
        action(n, "cancelOrder", "cancel-" + oid)
        until(n, lambda: not n.v.cancel_pending)
        before = state(n)
        self.assertEqual(result(before, "cancel-" + oid)["actionStatus"], "FINISHED")
        self.assertTrue(before["loads"], "취소해도 적재물은 남는다")
        return n, before

    def test_fresh_hard_drop_after_cancel_unloads_at_the_new_destination(self):
        n, before = self.cancelled_while_loaded("RESUME-DROP")
        order = resume_order(n, "RESUME-DROP", "D_S4", before, [(-1, handling("drop", "RESUME-DROP-drop-u1"))])
        send(n, order)
        n.tick(1000)
        after = state(n)
        self.assertFalse(after["errors"], after["errors"])
        self.assertEqual(after["lastNodeId"], "D_S4")
        self.assertFalse(after["loads"], "새 HARD drop 으로 하역돼야 한다")
        self.assertEqual(result(after, "RESUME-DROP-drop-u1")["actionStatus"], "FINISHED")

    def test_reusing_the_cancelled_action_id_is_rejected(self):
        n, before = self.cancelled_while_loaded("RESUME-REUSE")
        order = resume_order(n, "RESUME-REUSE", "D_S4", before, [(-1, handling("drop", "drop-1"))])
        after = send(n, order)
        self.assertTrue(after["errors"], "취소로 FAILED 가 된 옛 actionId 를 다른 위치에 재사용하면 거절된다")
        self.assertTrue(after["loads"])

    def test_without_drop_action_the_load_stays(self):
        """리뷰 재현 그대로: 액션이 없으면 하역하지 못한다(그래서 FMS 가 새 drop 을 담는다)."""
        n, before = self.cancelled_while_loaded("RESUME-NONE")
        send(n, resume_order(n, "RESUME-NONE", "D_S4", before, []))
        n.tick(1000)
        self.assertTrue(state(n)["loads"])


if __name__ == "__main__":
    unittest.main()
