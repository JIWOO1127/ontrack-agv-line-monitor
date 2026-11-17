import asyncio
import importlib.util
import json
import threading
import time
import unittest
from types import SimpleNamespace
from unittest.mock import patch

from production.factory import Factory
from production.node import ProductionNode, PLAN_TOPIC
from production.test_faults import M, START
from production.test_node import plan_msg

HAS_UA = importlib.util.find_spec("asyncua") is not None


class InputClient:
    def __init__(self):
        self.subscribed, self.published = [], []
        self.stopped = False

    def reconnect_delay_set(self, **kw): pass
    def connect_async(self, *args, **kw): pass
    def loop_start(self):
        self.on_connect(self, None, None, SimpleNamespace(is_failure=False), None)
    def subscribe(self, topic, qos):
        self.subscribed.append((topic, qos))
        return 0, 1
    def publish(self, *args, **kwargs):
        self.published.append(args)
        raise AssertionError("OPC UA mode must never publish MQTT")
    def disconnect(self): pass
    def loop_stop(self): self.stopped = True


class CaptureServer:
    def __init__(self, snapshot, **kwargs):
        self.snapshot = snapshot
        self.options = kwargs
        self.events = []
        self.closed = False
    async def __aenter__(self): return self
    async def __aexit__(self, *args): self.closed = True
    async def update(self, snapshot): self.snapshot = snapshot
    async def append_events(self, events, start): self.events.extend(events)
    async def heartbeat(self, dt): pass


@unittest.skipUnless(HAS_UA, "OPC UA 선택 의존성 필요")
class RuntimeTest(unittest.IsolatedAsyncioTestCase):
    async def test_plan_input_goes_to_opcua_events_with_zero_mqtt_publish(self):
        from production.opcua_runtime import MqttInput, OpcUaRunner
        f = Factory(M, START)
        node = ProductionNode(f)
        node.tick = lambda *a: self.fail("legacy MQTT tick called")
        node.initial_messages = lambda: self.fail("legacy MQTT initial output called")
        client = InputClient()
        transport = MqttInput(node.subscriptions, "localhost", 1883, client=client)
        transport._on_message(client, None, SimpleNamespace(topic=PLAN_TOPIC, payload=plan_msg().encode(), retain=False))
        captures = []
        def server_factory(*args, **kwargs):
            captures.append(CaptureServer(*args, **kwargs))
            return captures[-1]
        await OpcUaRunner(node, transport, server_factory=server_factory).run(duration=0.15)
        self.assertTrue(any(type(e).__name__ == "BodyRegistered" for e in captures[0].events))
        self.assertEqual([], client.published)
        self.assertFalse(captures[0].options["preview_only"])
        self.assertTrue(captures[0].closed)
        self.assertTrue(client.stopped)
        self.assertEqual(set(node.subscriptions), {t for t, _ in client.subscribed})

    async def test_queue_overflow_fails_explicitly_and_mqtt_is_stopped(self):
        from production.opcua_runtime import MqttInput, OpcUaRunner
        node = ProductionNode(Factory(M, START))
        client = InputClient()
        transport = MqttInput(node.subscriptions, "localhost", 1883, client=client, queue_size=1)
        msg = SimpleNamespace(topic=PLAN_TOPIC, payload=plan_msg().encode(), retain=False)
        transport._on_message(client, None, msg)
        transport._on_message(client, None, msg)
        with self.assertRaises(RuntimeError):
            await OpcUaRunner(node, transport, server_factory=CaptureServer).run(duration=0.1)
        self.assertTrue(client.stopped)
        self.assertEqual([], client.published)

    async def test_server_start_failure_stops_input_without_mqtt_fallback(self):
        from production.opcua_runtime import MqttInput, OpcUaRunner
        node = ProductionNode(Factory(M, START))
        client = InputClient()
        transport = MqttInput(node.subscriptions, "localhost", 1883, client=client)
        class BrokenServer(CaptureServer):
            async def __aenter__(self): raise OSError("port busy")
        with self.assertRaises(OSError):
            await OpcUaRunner(node, transport, server_factory=BrokenServer).run()
        self.assertTrue(client.stopped)
        self.assertEqual([], client.published)

    async def test_connect_timeout_cleans_up_server(self):
        from production.opcua_runtime import MqttInput, OpcUaRunner
        node = ProductionNode(Factory(M, START))
        client = InputClient()
        client.loop_start = lambda: None
        transport = MqttInput(node.subscriptions, "localhost", 1883, client=client)
        captured = CaptureServer(node.f.observation_snapshot())
        with self.assertRaises(TimeoutError):
            await OpcUaRunner(node, transport, server_factory=lambda *a, **kw: captured).run(connect_timeout=0.01)
        self.assertTrue(captured.closed)
        self.assertTrue(client.stopped)

    def test_cli_selects_opcua_by_default_and_rejects_live_speedup(self):
        from production.__main__ import main
        from production.opcua_runtime import OpcUaRunner
        with patch.object(OpcUaRunner, "run", return_value=None) as run:
            # AsyncMock이 만들어진다. 실제 소켓 없이 기본 분기만 검증한다.
            main(["--duration", "1"])
            run.assert_awaited_once()
        with self.assertRaises(SystemExit) as exc:
            main(["--time-scale", "2"])
        self.assertEqual(2, exc.exception.code)

    def test_cli_waits_for_hardware_by_default_and_standalone_is_explicit(self):
        from production.__main__ import main
        from production.opcua_runtime import OpcUaRunner
        for args, required in (([], True), (["--standalone"], False)):
            with self.subTest(args=args):
                with patch("production.__main__.ProductionNode", wraps=ProductionNode) as create_node:
                    with patch.object(OpcUaRunner, "run", return_value=None):
                        main(["--duration", "1", *args])
                self.assertEqual(required, create_node.call_args.kwargs["require_equipment"])
