"""T3-18: FMS 합의의 base/horizon·명시적 취급·통신 복귀 장벽 회귀."""
import copy
import json
import unittest
from agv.helpers import shortest_path, join, vda_order
from agv.test_node import make_node, M
from agv.test_instant_actions import action, result


def handling(kind, aid, load="BODY-1"):
    return {"actionId": aid, "actionType": kind, "blockingType": "HARD",
            "actionParameters": [{"key": "loadId", "value": load},
                                 {"key": "loadType", "value": "BODY"}]}


def cargo(oid="TASK", cut=None, cell="D_S2", start="D_WB"):
    path = join(shortest_path(M, start, "D_BF"), shortest_path(M, "D_BF", cell))
    data = vda_order("AGV-B01", oid, path)
    data["nodes"][path.index("D_BF")]["actions"] = [handling("pick", "pick-1")]
    data["nodes"][-1]["actions"] = [handling("drop", "drop-1")]
    if cut is not None:
        for i, n in enumerate(data["nodes"]):
            n["released"] = i <= cut
        for i, e in enumerate(data["edges"]):
            e["released"] = i < cut
    return data


def send(n, data):
    n.on_message(n.topic_order, json.dumps(data))
    return state(n)


def state(n):
    return json.loads(n.state_message()[1])


def extension(data, update=1):
    cut = max(i for i, item in enumerate(data["nodes"]) if item["released"])
    new = copy.deepcopy(data)
    new["orderUpdateId"] = update
    new["nodes"] = new["nodes"][cut:]
    new["edges"] = new["edges"][cut:]
    return new


def until(n, predicate, limit=3000):
    for _ in range(limit):
        n.tick(.1)
        if predicate():
            return
    raise AssertionError("조건에 도달하지 못함")


class ExtendedOrderTest(unittest.TestCase):
    def test_auto_mode_executes_hard_actions_without_explicit_cli_flag(self):
        n = make_node(dwell=.1)
        self.assertEqual('auto', n.v.handling_mode)
        send(n, cargo())
        self.assertTrue(n.v.explicit_handling)
        n.tick(1000)
        s = state(n)
        self.assertEqual('FINISHED', result(s, 'pick-1')['actionStatus'])
        self.assertEqual('FINISHED', result(s, 'drop-1')['actionStatus'])
        self.assertEqual([], s['loads'])

    def test_two_robots_can_overlap_head_on_without_fms_reservations(self):
        from agv.node import AgvNode
        from agv.vehicle import AgvVehicle
        a = make_node(dwell=.1)
        spec = next(s for s in M.agvs if s.agv_id == 'AGV-B02')
        b = AgvNode(AgvVehicle(spec, M, dwell_sec=.1))
        self.assertNotEqual((a.v.x, a.v.y), (b.v.x, b.v.y))  # 11/20: AGV마다 대기 자리가 다름
        start, end = 'D_WB', 'V_CB2'
        b.v.node = end
        b.v.x, b.v.y = M.nodes[end].x, M.nodes[end].y
        send(a, vda_order(a.agv_id, 'HEAD-A', [start, end]))
        send(b, vda_order(b.agv_id, 'HEAD-B', [end, start]))
        half = M.edge_length[(start, end)] / a.v.spec.speed_empty_mps / 2
        a.tick(half)
        b.tick(half)
        self.assertAlmostEqual(a.v.x, b.v.x)
        self.assertAlmostEqual(a.v.y, b.v.y)
        self.assertTrue(a.v.driving)
        self.assertTrue(b.v.driving)
        self.assertFalse(a.v.errors or b.v.errors)

    def test_policy_a_replacement_can_run_while_old_agv_remains_recovery_locked(self):
        from agv.node import AgvNode
        from agv.vehicle import AgvVehicle
        old = make_node(dwell=1)
        send(old, cargo())
        old.tick(.1)
        old.transport_disconnected()
        position = old.v.progress
        old.tick(15)  # FMS waiting policy is outside the simulator; old robot must stay frozen.
        self.assertEqual(position, old.v.progress)
        self.assertEqual([], old.v.loads)
        spec = next(a for a in M.agvs if a.agv_id == 'AGV-B02')
        replacement = AgvNode(AgvVehicle(spec, M, dwell_sec=1, handling_mode='explicit'))
        data = cargo(start=M.stations[spec.home_station].node_id)  # 대체 AGV는 자기 대기 자리에서 출발
        data['serialNumber'] = replacement.agv_id
        data['orderUpdateId'] = 1
        self.assertEqual(1, send(replacement, data)['orderUpdateId'])
        replacement.tick(1000)
        self.assertEqual('DONE', replacement.v.phase.value)
        old.transport_connected()
        old.tick(1)
        self.assertEqual(position, old.v.progress)
        self.assertEqual('TASK', send(old, cargo(oid='NEW-JOB'))['orderId'])
        action(old, 'cancelOrder', 'cancel-recovered')
        old.tick(1000)
        self.assertEqual('FINISHED', result(state(old), 'cancel-recovered')['actionStatus'])
        self.assertEqual([], old.v.loads)
        self.assertEqual('DONE', replacement.v.phase.value)

    def test_periodic_state_uses_wall_time_when_simulation_is_slowed(self):
        n = make_node()
        state(n)
        for _ in range(9):
            self.assertEqual([], n.tick(.01, wall_dt=.1))
        self.assertEqual(1, len(n.tick(.01, wall_dt=.1)))

    def test_horizon_is_never_entered_or_executed(self):
        n = make_node(dwell=1)
        data = cargo(cut=1)
        send(n, data)
        n.tick(1000)
        s = state(n)
        self.assertEqual(data["nodes"][1]["nodeId"], s["lastNodeId"])
        self.assertFalse(s["driving"])
        self.assertTrue(s["nodeStates"])
        self.assertTrue(all(not item["released"] for item in s["nodeStates"]))
        self.assertTrue(all(not item["released"] for item in s["edgeStates"]))
        self.assertEqual([], s["loads"])
        self.assertEqual("WAITING", result(s, "pick-1")["actionStatus"])

    def test_extension_while_moving_preserves_position_and_continues(self):
        n = make_node(dwell=1)
        data = cargo(cut=1)
        send(n, data)
        n.tick(.5)
        before = (n.v.x, n.v.y, n.v.progress)
        new = extension(data)
        for item in new["nodes"] + new["edges"]:
            item["released"] = True
        s = send(n, new)
        self.assertEqual(1, s["orderUpdateId"])
        self.assertEqual(before, (n.v.x, n.v.y, n.v.progress))
        until(n, lambda: n.v.phase.value == "DONE")
        self.assertEqual("FINISHED", result(state(n), "drop-1")["actionStatus"])

    def test_waiting_robot_resumes_on_release(self):
        n = make_node(dwell=1)
        data = cargo(cut=1)
        send(n, data)
        n.tick(100)
        new = extension(data)
        for item in new["nodes"] + new["edges"]:
            item["released"] = True
        send(n, new)
        n.tick(.5)
        self.assertTrue(n.v.driving)

    def test_horizon_can_change_to_s4_before_pick(self):
        n = make_node()
        data = cargo(cut=1)
        send(n, data)
        anchor = data["nodes"][1]
        path = join(shortest_path(M, anchor["nodeId"], "D_BF"), shortest_path(M, "D_BF", "D_S4"))
        new = vda_order(n.agv_id, "TASK", path)
        new["orderUpdateId"] = 1
        for item in new["nodes"] + new["edges"]:
            item["sequenceId"] += anchor["sequenceId"]
        new["nodes"][path.index("D_BF")]["actions"] = [handling("pick", "pick-1")]
        new["nodes"][-1]["actions"] = [handling("drop", "drop-s4")]
        s = send(n, new)
        self.assertEqual(1, s["orderUpdateId"])
        self.assertEqual("D_S4", s["nodeStates"][-1]["nodeId"])
        self.assertNotIn("drop-1", [a["actionId"] for a in s["actionStates"]])

    def test_waiting_drop_can_keep_action_id_when_moved_with_horizon(self):
        n = make_node(dwell=1)
        data = cargo(cut=1)
        send(n, data)
        anchor = data["nodes"][1]
        path = join(shortest_path(M, anchor["nodeId"], "D_BF"), shortest_path(M, "D_BF", "D_S4"))
        new = vda_order(n.agv_id, "TASK", path)
        new["orderUpdateId"] = 1
        for item in new["nodes"]+new["edges"]:
            item["sequenceId"] += anchor["sequenceId"]
        new["nodes"][path.index("D_BF")]["actions"] = [handling("pick", "pick-1")]
        new["nodes"][-1]["actions"] = [handling("drop", "drop-1")]
        self.assertEqual(1, send(n, new)["orderUpdateId"])
        n.tick(1000)
        self.assertEqual("D_S4", n.v.node)
        self.assertEqual("FINISHED", result(state(n), "drop-1")["actionStatus"])

    def test_new_horizon_cannot_reuse_a_passed_base_action_id(self):
        n = make_node(dwell=1)
        data = cargo()
        bf = next(i for i, item in enumerate(data["nodes"]) if item["nodeId"] == "D_BF")
        cut = bf+1
        for i, item in enumerate(data["nodes"]):
            item["released"] = i <= cut
        for i, item in enumerate(data["edges"]):
            item["released"] = i < cut
        send(n, data)
        until(n, lambda: n.v.phase.value == "WAITING")
        new = extension(data)
        new["nodes"][-1]["actions"] = [handling("pick", "pick-1")]
        self.assertEqual(0, send(n, new)["orderUpdateId"])
        self.assertEqual(["BODY-1"], n.v.loads)

    def test_base_content_and_anchor_action_cannot_be_rewritten(self):
        for edit in (lambda d: d["nodes"][0].update(nodeId="D_S4"),
                     lambda d: d["nodes"][0]["actions"].append(handling("pick", "bad"))):
            n = make_node()
            old = cargo(cut=1)
            send(n, old)
            new = extension(old)
            edit(new)
            s = send(n, new)
            self.assertEqual(0, s["orderUpdateId"])
            self.assertTrue(s["errors"])

    def test_invalid_release_layout_is_rejected_without_mutating_order(self):
        for edit in (lambda d: d["nodes"][0].update(released=False),
                     lambda d: d["edges"][0].update(released=True),
                     lambda d: d["nodes"][-1].update(released=True),
                     lambda d: d["nodes"][1].update(released="true")):
            n = make_node()
            data = cargo(cut=0)
            edit(data)
            s = send(n, data)
            self.assertEqual("", s["orderId"])
            self.assertTrue(s["errors"])

    def test_same_version_different_content_is_not_silently_accepted(self):
        n = make_node()
        data = cargo(cut=1)
        send(n, data)
        altered = copy.deepcopy(data)
        altered["nodes"][-1]["actions"][0]["actionId"] = "different"
        self.assertTrue(send(n, altered)["errors"])
        self.assertEqual(0, n.v.order_update_id)

    def test_pick_drop_result_and_load_are_atomic_and_replay_safe(self):
        n = make_node(dwell=1)
        data = cargo()
        send(n, data)
        until(n, lambda: bool(n.v.loads))
        s = state(n)
        self.assertEqual("FINISHED", result(s, "pick-1")["actionStatus"])
        self.assertEqual("BODY-1", s["loads"][0]["loadId"])
        before = (n.v.node, n.v.progress, list(n.v.loads))
        send(n, data)
        self.assertEqual(before, (n.v.node, n.v.progress, n.v.loads))
        until(n, lambda: n.v.phase.value == "DONE")
        s = state(n)
        self.assertEqual("FINISHED", result(s, "drop-1")["actionStatus"])
        self.assertEqual([], s["loads"])

    def test_large_tick_still_reports_pick_load_before_drop_empty(self):
        n = make_node(dwell=1)
        send(n, cargo())
        states = [json.loads(m[1]) for m in n.tick(1000)]
        picked = [s for s in states if s["loads"] and any(a["actionId"] == "pick-1" and a["actionStatus"] == "FINISHED" for a in s["actionStates"])]
        self.assertTrue(picked)
        self.assertEqual([], states[-1]["loads"])
        self.assertEqual("FINISHED", result(states[-1], "drop-1")["actionStatus"])

    def test_pick_drop_failures_do_not_change_load_or_finish_order(self):
        n = make_node(dwell=1)
        data = vda_order(n.agv_id, "BAD", [n.v.node])
        data["nodes"][0]["actions"] = [handling("drop", "wrong-drop")]
        send(n, data)
        n.tick(5)
        self.assertEqual("FAILED", result(state(n), "wrong-drop")["actionStatus"])
        self.assertEqual([], n.v.loads)
        self.assertNotEqual("DONE", n.v.phase.value)

    def test_automatic_pick_is_disabled_on_action_order(self):
        n = make_node(dwell=1)
        path = join(shortest_path(M, "D_WB", "D_BF"), shortest_path(M, "D_BF", "D_S2"))
        data = vda_order(n.agv_id, "NO-PICK", path)
        data["nodes"][-1]["actions"] = [handling("drop", "drop")]
        send(n, data)
        n.tick(1000)
        self.assertEqual([], n.v.loads)
        self.assertEqual("FAILED", result(state(n), "drop")["actionStatus"])

    def test_duplicate_or_changed_action_id_is_rejected(self):
        n = make_node()
        data = cargo()
        data["nodes"][-1]["actions"][0]["actionId"] = "pick-1"
        self.assertEqual("", send(n, data)["orderId"])

    def test_disconnect_freezes_motion_and_reconnect_does_not_resume(self):
        n = make_node()
        send(n, cargo())
        n.tick(1)
        before = (n.v.x, n.v.y, n.v.progress)
        n.transport_disconnected()
        n.tick(50)
        n.transport_connected()
        n.tick(50)
        self.assertEqual(before, (n.v.x, n.v.y, n.v.progress))
        self.assertFalse(state(n)["driving"])
        self.assertEqual(0, send(n, extension(cargo(cut=1)))["orderUpdateId"])
        action(n, "cancelOrder", "recovery-cancel")
        until(n, lambda: result(state(n), "recovery-cancel")["actionStatus"] == "FINISHED")
        self.assertEqual([], state(n)["loads"])
        self.assertEqual([], state(n)["nodeStates"])

    def test_disconnect_during_pick_keeps_handling_frozen_until_cancel(self):
        n = make_node(dwell=5)
        send(n, cargo())
        until(n, lambda: n.v.dwell_kind == "pick")
        left = n.v.dwell_left
        n.transport_disconnected()
        n.tick(100)
        n.transport_connected()
        n.tick(100)
        self.assertEqual(left, n.v.dwell_left)
        self.assertEqual([], n.v.loads)
        s = action(n, "cancelOrder", "cancel-pick")
        self.assertEqual("FINISHED", result(s, "cancel-pick")["actionStatus"])
        self.assertEqual("FAILED", result(s, "pick-1")["actionStatus"])
        self.assertEqual([], s["loads"])

    def test_loaded_recovery_cancel_preserves_actual_load(self):
        n = make_node(dwell=1)
        send(n, cargo())
        until(n, lambda: bool(n.v.loads))
        n.transport_disconnected()
        n.transport_connected()
        action(n, "cancelOrder", "loaded-cancel")
        until(n, lambda: result(state(n), "loaded-cancel")["actionStatus"] == "FINISHED")
        self.assertEqual([{"loadId": "BODY-1", "loadType": "BODY"}], state(n)["loads"])

    def test_higher_horizon_update_does_not_restart_completed_pick(self):
        n = make_node(dwell=1)
        data = cargo()
        pick_index = next(i for i, item in enumerate(data["nodes"]) if item["nodeId"] == "D_BF")
        for i, item in enumerate(data["nodes"]):
            item["released"] = i <= pick_index
        for i, item in enumerate(data["edges"]):
            item["released"] = i < pick_index
        send(n, data)
        until(n, lambda: bool(n.v.loads) and n.v.phase.value == "WAITING")
        new = extension(data)
        for item in new["nodes"]+new["edges"]:
            item["released"] = True
        s = send(n, new)
        self.assertEqual(1, s["orderUpdateId"])
        self.assertEqual("FINISHED", result(s, "pick-1")["actionStatus"])
        self.assertNotEqual("pick", n.v.dwell_kind)
        until(n, lambda: n.v.phase.value == "DONE")
        self.assertEqual([], n.v.loads)

    def test_changed_horizon_action_is_rejected_atomically(self):
        n = make_node()
        data = cargo(cut=1)
        send(n, data)
        new = extension(data)
        pick = next(a for item in new["nodes"] for a in item["actions"] if a["actionType"] == "pick")
        pick["actionParameters"][0]["value"] = "OTHER-BODY"
        for item in new["nodes"]+new["edges"]:
            item["released"] = True
        s = send(n, new)
        self.assertEqual(0, s["orderUpdateId"])
        self.assertTrue(s["errors"])
        self.assertFalse(n.v.plan.nodes[-1]["released"])

    def test_wrong_load_drop_fails_without_losing_the_real_body(self):
        n = make_node(dwell=1)
        data = cargo()
        data["nodes"][-1]["actions"] = [handling("drop", "wrong-body", "BODY-2")]
        send(n, data)
        n.tick(1000)
        self.assertEqual(["BODY-1"], n.v.loads)
        self.assertEqual("FAILED", result(state(n), "wrong-body")["actionStatus"])

    def test_second_pick_fails_without_duplicating_load(self):
        n = make_node(dwell=1)
        data = cargo()
        data["nodes"][-1]["actions"] = [handling("pick", "second-pick")]
        send(n, data)
        n.tick(1000)
        self.assertEqual(["BODY-1"], n.v.loads)
        self.assertEqual("FAILED", result(state(n), "second-pick")["actionStatus"])

    def test_cancel_retry_after_another_disconnect_requires_fms_command(self):
        n = make_node()
        send(n, cargo())
        n.tick(.1)
        action(n, "cancelOrder", "cancel")
        n.transport_disconnected()
        n.transport_connected()
        position = n.v.progress
        n.tick(10)
        self.assertEqual(position, n.v.progress)
        action(n, "cancelOrder", "cancel")
        until(n, lambda: result(state(n), "cancel")["actionStatus"] == "FINISHED")

    def test_explicit_mode_never_infers_automatic_pick_even_with_empty_actions(self):
        n = make_node()
        n.v.handling_mode = "explicit"
        data = cargo()
        for item in data["nodes"]:
            item["actions"] = []
        send(n, data)
        messages = n.tick(1000)
        self.assertTrue(messages)
        self.assertTrue(all(not json.loads(m[1])["loads"] for m in messages))
        self.assertEqual("DONE", n.v.phase.value)

    def test_pause_freezes_pick_and_cancel_marks_unfinished_actions_failed(self):
        n = make_node(dwell=5)
        send(n, cargo())
        until(n, lambda: n.v.dwell_kind == "pick")
        action(n, "startPause", "pause")
        remaining = n.v.dwell_left
        n.tick(100)
        self.assertEqual(remaining, n.v.dwell_left)
        s = action(n, "cancelOrder", "cancel")
        self.assertEqual("FAILED", result(s, "pick-1")["actionStatus"])
        self.assertEqual("FAILED", result(s, "drop-1")["actionStatus"])
        self.assertEqual([], s["loads"])

    def test_bad_actions_and_edge_actions_are_rejected_before_execution(self):
        for edit in (lambda d: d["nodes"][-1]["actions"][0].update(blockingType="SOFT"),
                     lambda d: d["nodes"][-1]["actions"][0].update(actionType="unsupported"),
                     lambda d: d["nodes"][-1]["actions"][0].update(actionParameters=[]),
                     lambda d: d["edges"][0].update(actions=[handling("pick", "on-edge")])):
            n = make_node()
            data = cargo()
            edit(data)
            self.assertEqual("", send(n, data)["orderId"])

    def test_idle_reconnection_accepts_work_without_spurious_cancel(self):
        n = make_node()
        n.transport_disconnected()
        self.assertEqual("", send(n, cargo())["orderId"])
        n.transport_connected()
        self.assertEqual("TASK", send(n, cargo())["orderId"])

    def test_legacy_to_action_mode_cannot_change_in_the_middle_of_an_order(self):
        n = make_node()
        data = cargo()
        for item in data["nodes"]:
            item["actions"] = []
        send(n, data)
        new = vda_order(n.agv_id, "TASK", shortest_path(M, "D_S2", "D_Q1"))
        new["orderUpdateId"] = 1
        offset = data["nodes"][-1]["sequenceId"]
        for i, item in enumerate(new["nodes"]):
            item["sequenceId"] += offset
            item["released"] = i == 0
        for item in new["edges"]:
            item["sequenceId"] += offset
            item["released"] = False
        new["nodes"][-1]["actions"] = [handling("drop", "new-drop")]
        self.assertEqual(0, send(n, new)["orderUpdateId"])
        self.assertFalse(n.v.explicit_handling)


if __name__ == "__main__":
    unittest.main()
