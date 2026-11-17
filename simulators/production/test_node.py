import json
import unittest
from datetime import datetime, timezone

from common import masterdata
from production.factory import Factory
from production.node import FMS_TASK_TOPIC, PLAN_TOPIC, ProductionNode

M = masterdata.load()
START = datetime(2026, 11, 16, 1, 0, 0, tzinfo=timezone.utc)
FIXED_NOW = datetime(2026, 11, 16, 1, 15, 30, 123000, tzinfo=timezone.utc)  # 한국 시간 10:15:30.123


def make(**kw):
    return ProductionNode(Factory(M, START, **kw), now_fn=lambda: FIXED_NOW)


def plan_msg(plan_id="PLAN-1", version=1, spec="CARGO", qty=1):
    return json.dumps({"msg_id": "m", "ts": "2026-11-16T10:00:00+09:00", "plan_id": plan_id, "version": version,
                       "items": [{"seq": 1, "spec": spec, "qty": qty, "planned_start": None, "priority": 0}]})


def task_msg(task_id, status, body, to_station="ST-S2-N"):
    return json.dumps({"task_id": task_id, "status": status, "body_no": body, "to_station": to_station})


def drive(node, seconds):
    out = []
    for _ in range(int(seconds)):
        out += node.tick(1.0, 1.0)
    return out


def bodies(out, event_type="STEP", **match):
    res = []
    for topic, payload, _, _ in out:
        if topic != "ontrack/v1/vehicle/event":
            continue
        d = json.loads(payload)
        if d["event_type"] == event_type and all(d.get(k) == v for k, v in match.items()):
            res.append(d)
    return res


class ProductionNodeTest(unittest.TestCase):
    def test_plan_message_starts_production_and_events_are_published_with_real_kst_ts(self):
        node = make()
        node.on_message(PLAN_TOPIC, plan_msg())
        out = drive(node, 3)
        reg = bodies(out, "BODY_REGISTERED")
        self.assertEqual(1, len(reg))
        self.assertEqual(("PV5-261116-0001", "CARGO", "PLAN-1", 1),
                         (reg[0]["body_no"], reg[0]["spec"], reg[0]["plan_id"], reg[0]["plan_seq"]))
        self.assertEqual("2026-11-16T10:15:30.123+09:00", reg[0]["ts"], "시뮬레이션이 아니라 실제 시각")
        self.assertTrue(all(m[2] == 1 and m[3] == m[0].endswith("/status") for m in out),
                        "QoS 1, 상태만 retained")

    def test_initial_status_is_retained_and_events_are_not(self):
        node = make()
        initial = node.initial_messages()
        self.assertTrue(initial)
        self.assertTrue(all(topic.endswith("/status") and qos == 1 and retain
                            for topic, _, qos, retain in initial))
        node.on_message(PLAN_TOPIC, plan_msg())
        out = drive(node, 1)
        events = [m for m in out if m[0].endswith("/event")]
        self.assertTrue(events)
        self.assertTrue(all(not m[3] for m in events))

    def test_explicit_leg_does_not_require_task_id_suffix_and_bad_delivery_can_retry(self):
        node = make()
        node.on_message(PLAN_TOPIC, plan_msg())
        drive(node, 621)
        body = "PV5-261116-0001"
        task = {"task_id": "T-000123", "type": "BODY_TRANSFER", "leg": 1, "body_no": body}
        node.on_message(FMS_TASK_TOPIC, json.dumps({**task, "status": "TO_DROPOFF"}))
        self.assertEqual("TRANSIT", node.f.bodies[body].state)
        node.on_message(FMS_TASK_TOPIC, json.dumps({**task, "status": "COMPLETED", "to_station": "ST-Q1-IN"}))
        self.assertEqual("TRANSIT", node.f.bodies[body].state, "카고 첫 구간은 Q1으로 내려놓지 않는다")
        node.on_message(FMS_TASK_TOPIC, json.dumps({**task, "status": "COMPLETED", "to_station": "ST-S2-N"}))
        self.assertEqual("S2", node.f.bodies[body].zone, "실패 입력이 멱등 키를 선점하면 안 된다")

    def test_bad_task_identifiers_and_leg_do_not_crash(self):
        node = make()
        for data in ({"task_id": [], "status": "COMPLETED", "body_no": "B"},
                     {"task_id": "T", "status": [], "body_no": "B"},
                     {"task_id": "T", "status": "TO_DROPOFF", "body_no": "B", "leg": True}):
            node.on_message(FMS_TASK_TOPIC, json.dumps(data))
        self.assertEqual(3, len(node.ignored))

    def test_same_plan_twice_makes_one_vehicle(self):
        node = make()
        node.on_message(PLAN_TOPIC, plan_msg())
        node.on_message(PLAN_TOPIC, plan_msg())
        out = drive(node, 600)
        self.assertEqual(1, len(bodies(out, "BODY_REGISTERED")))

    def test_bad_messages_are_ignored_and_noted(self):
        node = make()
        node.on_message(PLAN_TOPIC, "{not json")
        node.on_message(PLAN_TOPIC, plan_msg(spec="NOPE"))
        node.on_message(PLAN_TOPIC, json.dumps({"version": 1}))
        self.assertEqual(3, len(node.ignored))
        self.assertEqual([], bodies(drive(node, 3), "BODY_REGISTERED"))

    def test_fms_task_messages_move_the_body_between_bf_cell_and_q1(self):
        node = make()
        node.on_message(PLAN_TOPIC, plan_msg())
        out = drive(node, 700)
        self.assertEqual(1, len(bodies(out, step_id="BF", phase="ARRIVE")))
        body = "PV5-261116-0001"
        node.on_message(FMS_TASK_TOPIC, task_msg("PLAN-1-1-1-L1", "TO_DROPOFF", body))
        out = drive(node, 1)
        self.assertEqual(1, len(bodies(out, step_id="BF", phase="END")), "싣고 출발 → BF 에서 빠진다")
        node.on_message(FMS_TASK_TOPIC, task_msg("PLAN-1-1-1-L1", "COMPLETED", body, "ST-S2-N"))
        out = drive(node, 1)
        self.assertEqual(1, len(bodies(out, step_id="S2", phase="ARRIVE")), "내림 → 그 셀에서 공정이 시작된다")
        self.assertEqual([], node.ignored)

    def test_the_same_task_status_is_handled_once(self):
        node = make()
        node.on_message(PLAN_TOPIC, plan_msg())
        drive(node, 700)
        body = "PV5-261116-0001"
        for _ in range(3):
            node.on_message(FMS_TASK_TOPIC, task_msg("PLAN-1-1-1-L1", "TO_DROPOFF", body))
        self.assertEqual([], node.ignored, "같은 상태가 다시 와도 두 번 처리하지 않는다")

    def test_unknown_station_or_task_id_is_noted_not_fatal(self):
        node = make()
        node.on_message(PLAN_TOPIC, plan_msg())
        drive(node, 700)
        body = "PV5-261116-0001"
        node.on_message(FMS_TASK_TOPIC, task_msg("PLAN-1-1-1-L1", "TO_DROPOFF", body))
        node.on_message(FMS_TASK_TOPIC, task_msg("PLAN-1-1-1-L1", "COMPLETED", body, "ST-NOPE"))
        node.on_message(FMS_TASK_TOPIC, task_msg("BAD-ID", "TO_DROPOFF", body))
        self.assertEqual(2, len(node.ignored))

    def test_equipment_and_line_status_are_resent_every_wall_second_not_before(self):
        node = make()
        first = node.tick(0.4, 0.4)
        second = node.tick(0.4, 0.4)
        third = node.tick(0.4, 0.4)  # 합쳐서 1.2 초 → 한 번 재전송
        status = lambda out: [m for m in out if "/status" in m[0]]
        self.assertEqual([], status(second))
        equip_rows = 21  # 기준정보 23개에서 실물 S1-PLC1/Q-CV1 제외
        self.assertEqual(equip_rows + 7, len(status(third)), "실물 제외 가상 설비 + 라인 7구역(IN, M1~M5, BF)")
        self.assertTrue(any(m[0] == "ontrack/v1/line/BF/status" for m in status(third)))

    def test_initial_messages_show_only_simulated_equipment_idle(self):
        out = make().initial_messages()
        equip = [json.loads(p) for t, p, _, _ in out if "/equip/" in t]
        self.assertEqual({"IDLE"}, {e["state"] for e in equip})
        self.assertNotIn("S1-PLC1", {e["equip_id"] for e in equip})
        self.assertNotIn("Q-CV1", {e["equip_id"] for e in equip})
        self.assertIn("S1-EQ1", {e["equip_id"] for e in equip})

    def test_time_scale_does_not_push_ts_into_the_future(self):
        node = make()
        node.on_message(PLAN_TOPIC, plan_msg())
        out = node.tick(60.0, 0.1)  # 배속 600 배라도 ts 는 실제 시각
        for t, payload, _, _ in out:
            self.assertEqual("2026-11-16T10:15:30.123+09:00", json.loads(payload)["ts"])


if __name__ == "__main__":
    unittest.main()
