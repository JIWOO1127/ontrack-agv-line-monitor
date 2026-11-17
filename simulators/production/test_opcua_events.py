import json
import unittest
from datetime import datetime, timezone

from production.opcua_events import EventBuffer, event_message_id
from production.events import Step, EquipStatus

START = datetime(2026, 11, 17, tzinfo=timezone.utc)


class EventBufferTest(unittest.TestCase):
    def test_prepare_does_not_mutate_original_and_ignores_status(self):
        buffer = EventBuffer()
        prepared = buffer.prepare([EquipStatus(1, "S2-EQ1", "RUN"), Step(1, "B", "S2", "START")], START)
        self.assertEqual(0, buffer.last_seq)
        self.assertEqual([], buffer.rows)
        self.assertEqual(1, prepared.last_seq)
        row = json.loads(prepared.rows[0])
        self.assertEqual("vehicle/event", row["topic"])
        self.assertEqual("2026-11-17T09:00:01.000+09:00", row["t"])
        self.assertNotIn("msg_id", row["body"])
        self.assertEqual(event_message_id(buffer.run_id, 1), event_message_id(prepared.run_id, 1))

    def test_sequence_overflow_fails_without_overwriting_old_buffer(self):
        buffer = EventBuffer(last_seq=2**32-1)
        with self.assertRaises(OverflowError):
            buffer.prepare([Step(1, "B", "S2", "START")], START)
        self.assertEqual(2**32-1, buffer.last_seq)
        self.assertEqual([], buffer.rows)

    def test_new_server_model_has_new_run_id_and_capacity_is_validated(self):
        self.assertNotEqual(EventBuffer().run_id, EventBuffer().run_id)
        for value in (0, -1, True, 1.5):
            with self.assertRaises(ValueError):
                EventBuffer(value)
