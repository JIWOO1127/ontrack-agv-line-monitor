import asyncio
import json
import uuid
import importlib.util
import socket
import unittest
from datetime import datetime, timezone

from production.factory import Factory
from production.test_faults import M, START, cell_with_body

HAS_ASYNCUA = importlib.util.find_spec("asyncua") is not None


@unittest.skipUnless(HAS_ASYNCUA, "requirements-opcua.txt 설치 후 가상환경에서 실행")
class OpcUaStateTest(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        from asyncua import Client, ua
        from production.opcua_state import OpcUaStateServer, NAMESPACE_URI
        self.ua = ua
        with socket.socket() as sock:
            sock.bind(("127.0.0.1", 0))
            port = sock.getsockname()[1]
        self.endpoint = f"opc.tcp://127.0.0.1:{port}/ontrack/"
        self.factory = cell_with_body()
        self.server = OpcUaStateServer(self.factory.observation_snapshot(), endpoint=self.endpoint)
        await self.server.__aenter__()
        self.addAsyncCleanup(self.server.__aexit__, None, None, None)
        self.client = Client(self.endpoint)
        await self.client.connect()
        self.addAsyncCleanup(self.client.disconnect)
        self.idx = await self.client.get_namespace_index(NAMESPACE_URI)

    def node(self, path):
        return self.client.get_node(self.ua.NodeId(path.replace("/", "."), self.idx))

    async def test_separate_equipment_read_types_and_access(self):
        self.assertEqual("RUN", await self.node("Equip/S2-EQ1/State").read_value())
        self.assertEqual("RUN", await self.node("Equip/S2-EQ2/State").read_value())
        self.assertEqual("PV5-261116-0001", await self.node("Equip/S2-EQ1/CurrentBody").read_value())
        self.assertEqual(self.ua.VariantType.String, await self.node("Equip/S2-EQ1/State").read_data_type_as_variant_type())
        self.assertEqual(self.ua.VariantType.Int32, await self.node("Line/BF/Occupied").read_data_type_as_variant_type())
        self.assertEqual(self.ua.VariantType.Int32, await self.node("Cells/S4/Kits/KIT-S1/Stock").read_data_type_as_variant_type())
        with self.assertRaises(self.ua.UaStatusCodeError):
            await self.node("Equip/S2-EQ1/State").write_value("FAULT")
        with self.assertRaises(self.ua.UaStatusCodeError):
            await self.node("Equip/S1-PLC1/State").read_value()
        with self.assertRaises(self.ua.UaStatusCodeError):
            await self.node("Equip/Q-CV1/State").read_value()
        self.assertTrue(await self.node("Server/PreviewOnly").read_value())
        root = await self.client.nodes.objects.get_child([f"{self.idx}:OnTrackFactory"])
        children = await root.get_children()
        self.assertTrue(children)

    async def test_fault_update_has_per_equipment_revision_and_timestamp(self):
        before = await self.node("Equip/S2-EQ1/Revision").read_value()
        self.factory.inject_fault("S2-EQ1", "JAM")
        queued = list(self.factory.events)
        now = datetime(2026, 11, 17, 0, 0, tzinfo=timezone.utc)
        await self.server.update(self.factory.observation_snapshot(), observed_at=now)
        self.assertEqual(queued, self.factory.events)
        self.assertEqual("FAULT", await self.node("Equip/S2-EQ1/State").read_value())
        self.assertEqual("STOP", await self.node("Equip/S2-EQ2/State").read_value())
        self.assertEqual(before + 1, await self.node("Equip/S2-EQ1/Revision").read_value())
        dv = await self.node("Equip/S2-EQ1/State").read_data_value()
        self.assertEqual(now, dv.SourceTimestamp)
        # 다른 설비의 변화가 없는 경우 revision은 그대로다.
        self.assertEqual(1, await self.node("Equip/S3-EQ1/Revision").read_value())
        await self.server.update(self.factory.observation_snapshot(), observed_at=now)
        self.assertEqual(before + 1, await self.node("Equip/S2-EQ1/Revision").read_value())

    async def test_current_body_change_without_state_change_updates_revision(self):
        snapshot = self.factory.observation_snapshot()
        row = next(e for e in snapshot["equipments"] if e["equip_id"] == "S2-EQ1")
        row["current_body_no"] = "ANOTHER-BODY"
        await self.server.update(snapshot)
        self.assertEqual("RUN", await self.node("Equip/S2-EQ1/State").read_value())
        self.assertEqual("ANOTHER-BODY", await self.node("Equip/S2-EQ1/CurrentBody").read_value())
        self.assertEqual(2, await self.node("Equip/S2-EQ1/Revision").read_value())

    async def test_heartbeat_is_wall_elapsed_not_simulation_time(self):
        await self.server.heartbeat(0.4)
        self.assertEqual(0, await self.node("Server/Heartbeat").read_value())
        snapshot = self.factory.observation_snapshot()
        snapshot["sim_time_s"] += 1000
        await self.server.update(snapshot)
        await self.server.heartbeat(0.6)
        self.assertEqual(1, await self.node("Server/Heartbeat").read_value())
        with self.assertRaises(ValueError):
            await self.server.heartbeat(-1)

    async def test_invalid_update_rejected_before_any_partial_write(self):
        snapshot = self.factory.observation_snapshot()
        snapshot["equipments"][0]["state"] = "INVALID"
        with self.assertRaises(ValueError):
            await self.server.update(snapshot)
        self.assertEqual("RUN", await self.node("Equip/S2-EQ1/State").read_value())
        snapshot = self.factory.observation_snapshot()
        snapshot["inventories"][0]["stock"] = 2 ** 40
        with self.assertRaises(ValueError):
            await self.server.update(snapshot)

    async def test_snapshot_subscription_and_reconnect_read_current_state(self):
        event = asyncio.Event()
        seen = []
        class Handler:
            def datachange_notification(self, node, value, data):
                seen.append(value)
                if json.loads(value)["rev"] == 2:
                    event.set()
        subscription = await self.client.create_subscription(50, Handler())
        try:
            await subscription.subscribe_data_change(self.node("Equip/S2-EQ1/Snapshot"))
            self.factory.inject_fault("S2-EQ1", "JAM")
            await self.server.update(self.factory.observation_snapshot())
            await asyncio.wait_for(event.wait(), 5)
            self.assertIn(2, [json.loads(v)["rev"] for v in seen])
        finally:
            await subscription.delete()
        from asyncua import Client
        async with Client(self.endpoint) as another:
            self.assertEqual("FAULT", await another.get_node(
                self.ua.NodeId("Equip.S2-EQ1.State", self.idx)).read_value())

    async def test_probe_reads_one_atomic_json_per_equipment(self):
        from production.opcua_probe import read_equipment
        row = await read_equipment(self.client, self.idx, "S2-EQ1")
        self.assertEqual("RUN", row["state"])
        self.assertEqual(1, row["rev"])
        self.assertEqual("PV5-261116-0001", row["current_body_no"])
        self.assertIn("t", row)
        self.assertEqual(self.factory.observation_snapshot()["timestamp"], row["t"])
        with self.assertRaises(self.ua.UaStatusCodeError):
            await self.node("Equip/S2-EQ1/Snapshot").write_value("{}")

    async def test_bf_snapshot_changes_when_only_occupied_changes(self):
        snapshot = self.factory.observation_snapshot()
        before = json.loads(await self.node("Line/BF/Snapshot").read_value())
        next(r for r in snapshot["lines"] if r["zone_id"] == "BF")["occupied"] = 1
        await self.server.update(snapshot)
        after = json.loads(await self.node("Line/BF/Snapshot").read_value())
        self.assertEqual(before["state"], after["state"])
        self.assertEqual(before["rev"] + 1, after["rev"])
        self.assertEqual(1, after["occupied"])

    async def test_string_array_preserves_step_order_and_repeated_ng(self):
        from production.events import Step
        from production.opcua_probe import read_events
        events = [Step(1, "BODY", "S2", "ARRIVE"), Step(1, "BODY", "S2", "START"),
                  Step(2, "BODY", "S2", "END", "NG", "NG01"),
                  Step(2, "BODY", "S2", "START"), Step(3, "BODY", "S2", "END", "NG", "NG01")]
        self.assertEqual([], await self.node("Events/Buffer").read_value())
        await self.server.append_events(events, START)
        data = await self.node("Events/Buffer").read_value()
        self.assertTrue(all(isinstance(x, str) for x in data))
        self.assertEqual(self.ua.VariantType.String, await self.node("Events/Buffer").read_data_type_as_variant_type())
        batch = await read_events(self.client, self.idx)
        self.assertEqual([1, 2, 3, 4, 5], [e["seq"] for e in batch["events"]])
        self.assertEqual(["ARRIVE", "START", "END", "START", "END"], [e["body"]["phase"] for e in batch["events"]])
        self.assertEqual(2, sum(e["body"]["result"] == "NG" for e in batch["events"]))
        self.assertEqual(5, batch["last_seq"])
        self.assertFalse(batch["gap"])

    async def test_event_resume_gap_and_idempotent_message_ids(self):
        from production.events import Step
        from production.opcua_probe import read_events, event_message_id
        self.server.events.capacity = 2
        await self.server.append_events([Step(i, "B", "M1", "START") for i in range(1, 4)], START)
        first = await read_events(self.client, self.idx)
        self.assertTrue(first["gap"])
        self.assertEqual([2, 3], [e["seq"] for e in first["events"]])
        resumed = await read_events(self.client, self.idx, first["run_id"], 2)
        self.assertEqual([3], [e["seq"] for e in resumed["events"]])
        self.assertFalse(resumed["gap"])
        self.assertEqual(event_message_id(first["run_id"], 3), event_message_id(resumed["run_id"], 3))
        self.assertEqual(str(uuid.uuid5(uuid.UUID(first["run_id"]), "3")), event_message_id(first["run_id"], 3))
        changed_run = await read_events(self.client, self.idx, str(uuid.uuid4()), 999)
        self.assertEqual([2, 3], [e["seq"] for e in changed_run["events"]])
        empty = await read_events(self.client, self.idx, first["run_id"], 3)
        self.assertEqual([], empty["events"])

    async def test_event_write_order_commits_buffer_before_last_seq(self):
        from production.events import Step
        writes = []
        original = self.server._write
        async def record(path, value, kind, timestamp):
            writes.append(path)
            await original(path, value, kind, timestamp)
            if path == "Events/Buffer":
                from production.opcua_probe import read_events
                uncommitted = await read_events(self.client, self.idx)
                self.assertEqual(0, uncommitted["last_seq"])
                self.assertEqual([], uncommitted["events"])
        self.server._write = record
        await self.server.append_events([Step(1, "B", "M1", "ARRIVE")], START)
        self.assertEqual(["Events/Buffer", "Events/LastSeq"], writes)
