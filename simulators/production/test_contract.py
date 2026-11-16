import json
import re
import unittest
from datetime import datetime, timezone
from pathlib import Path

from production.contract import to_message
from production.events import BodyRegistered, EquipEvent, EquipStatus, LineStatus, Step

FIXTURES = Path(__file__).resolve().parents[2] / "docs" / "design" / "fixtures"
START = datetime(2026, 11, 16, 1, 0, 0, tzinfo=timezone.utc)


def fixture(name):
    return json.loads((FIXTURES / name).read_text(encoding="utf-8"))


class ContractTest(unittest.TestCase):
    def test_each_message_has_the_same_fields_as_its_fixture(self):
        cases = [
            (BodyRegistered(3.5, "PV5-261116-0003", "CARGO", "PLAN-261116-01", 3), "vehicle-event-body-registered.json"),
            (Step(3.5, "PV5-261116-0003", "S2", "END", "OK"), "vehicle-event-step.json"),
            (LineStatus(3.5, "BF", "RUN", 1, 2), "line-status.json"),
            (EquipStatus(3.5, "S2-EQ1", "RUN", "PV5-261116-0003"), "equip-status.json"),
        ]
        for event, name in cases:
            _, body = to_message(event, START)
            self.assertEqual(set(fixture(name)), set(body), name)

    def test_topics(self):
        topics = {
            to_message(BodyRegistered(0, "b", "CARGO", "P", 1), START)[0]: "ontrack/v1/vehicle/event",
            to_message(Step(0, "b", "M1", "ARRIVE"), START)[0]: "ontrack/v1/vehicle/event",
            to_message(LineStatus(0, "BF", "RUN", 0, 2), START)[0]: "ontrack/v1/line/BF/status",
            to_message(EquipStatus(0, "S2-EQ1", "IDLE"), START)[0]: "ontrack/v1/equip/S2-EQ1/status",
            to_message(EquipEvent(0, "S2-EQ2", "JUDGMENT", "b", "NG", "NG01"), START)[0]: "ontrack/v1/equip/S2-EQ2/event",
        }
        for got, want in topics.items():
            self.assertEqual(want, got)

    def test_ts_is_kst_with_milliseconds_and_msg_ids_differ(self):
        (_, a), (_, b) = to_message(Step(125, "b", "M1", "END"), START), to_message(Step(125, "b", "M1", "END"), START)
        self.assertEqual("2026-11-16T10:02:05.000+09:00", a["ts"])
        self.assertRegex(a["ts"], r"^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}\.\d{3}\+09:00$")
        self.assertNotEqual(a["msg_id"], b["msg_id"])

    def test_judgment_event_matches_the_contract_example(self):
        _, body = to_message(EquipEvent(0, "S2-EQ2", "JUDGMENT", "PV5-261116-0003", "NG", "NG03"), START)
        self.assertEqual({"msg_id", "ts", "equip_id", "event_type", "body_no", "result", "ng_code"}, set(body))

    def test_kit_events_carry_msg_id_ts_and_an_integer_stock_per_cell(self):
        _, used = to_message(EquipEvent(0, "S2-EQ1", "KIT_CONSUMED", "PV5-261116-0003", kit_code="KIT-S2", stock=5), START)
        _, supplied = to_message(EquipEvent(0, "S2-EQ1", "KIT_SUPPLIED", kit_code="KIT-S2", qty=3, stock=8), START)
        self.assertEqual({"msg_id", "ts", "equip_id", "event_type", "body_no", "kit_code", "stock"}, set(used))
        self.assertEqual({"msg_id", "ts", "equip_id", "event_type", "kit_code", "qty", "stock"}, set(supplied))
        self.assertIsInstance(used["stock"], int)
        self.assertIsInstance(supplied["stock"], int)

    def test_step_end_without_judgment_has_null_result(self):
        _, body = to_message(Step(0, "b", "M1", "END"), START)
        self.assertIsNone(body["result"])
        self.assertIsNone(body["ng_code"])


if __name__ == "__main__":
    unittest.main()
