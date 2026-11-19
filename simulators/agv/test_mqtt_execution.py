"""실제 Mosquitto + AGV runner. FMS 역할은 시험 peer이며 실물 AGV/설비에는 연결하지 않는다."""
import importlib.util
import json
import os
from pathlib import Path
import queue
import shutil
import socket
import subprocess
import tempfile
import threading
import time
import unittest

from agv.test_extended_orders import cargo, extension, handling, M
from agv.helpers import vda_order, shortest_path, join

BROKER = os.environ.get("MOSQUITTO_EXE") or shutil.which("mosquitto")


@unittest.skipUnless(BROKER and Path(BROKER).is_file() and importlib.util.find_spec("paho"),
                     "MOSQUITTO_EXE와 paho-mqtt 필요")
class MqttExecutionTest(unittest.TestCase):
    def setUp(self):
        import paho.mqtt.client as mqtt
        from agv.app import AgvRunner
        from agv.node import AgvNode
        from agv.vehicle import AgvVehicle
        self.runner_type, self.node_type, self.vehicle_type = AgvRunner, AgvNode, AgvVehicle
        self.directory = tempfile.TemporaryDirectory(prefix="ontrack-agv-")
        with socket.socket() as sock:
            sock.bind(("127.0.0.1", 0))
            self.port = sock.getsockname()[1]
        self.config = Path(self.directory.name)/"mosquitto.conf"
        self.config.write_text(f"listener {self.port} 127.0.0.1\nallow_anonymous true\npersistence false\n", encoding="utf-8")
        self.broker = None
        self.runners = []
        self.stop = threading.Event()
        self.subscribed = threading.Event()
        self.messages = queue.Queue()
        self.seen = []
        self.start_broker()
        self.peer = mqtt.Client(mqtt.CallbackAPIVersion.VERSION2, client_id="fms-contract-test")
        self.peer.reconnect_delay_set(min_delay=1, max_delay=1)
        self.peer.on_connect = lambda c, u, f, r, p: c.subscribe([("uagv/v2/ontrack/#", 1), ("ontrack/v1/fms/task", 1)])
        self.peer.on_subscribe = lambda *args: self.subscribed.set()
        self.peer.on_disconnect = lambda *args: self.subscribed.clear()
        self.peer.on_message = lambda c, u, m: self.messages.put((m.topic, json.loads(m.payload)))
        self.peer.connect("127.0.0.1", self.port, keepalive=5)
        self.peer.loop_start()
        self.assertTrue(self.subscribed.wait(5))
        self.ticker = threading.Thread(target=self.tick, daemon=True)
        self.ticker.start()

    def start_broker(self):
        self.broker = subprocess.Popen([BROKER, "-c", str(self.config)], stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL, creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
        end = time.monotonic()+5
        while time.monotonic() < end:
            try:
                with socket.create_connection(("127.0.0.1", self.port), timeout=.1):
                    return
            except OSError:
                time.sleep(.02)
        self.fail("Mosquitto 시작 실패")

    def tearDown(self):
        self.stop.set()
        self.ticker.join(2)
        for runner in self.runners:
            runner.stop()
        self.peer.disconnect()
        self.peer.loop_stop()
        if self.broker:
            self.broker.terminate()
            self.broker.wait(5)
        self.directory.cleanup()

    def tick(self):
        # 실제 소켓 시험에서 코어 시계만 빠르게 진행한다. wall-clock 성능 측정이 아니다.
        while not self.stop.wait(getattr(self, 'tick_interval', .01)):
            for runner in list(self.runners):
                if not runner.dropped:
                    runner.tick(getattr(self, 'sim_tick', .25))

    def robot(self, aid="AGV-B01", dwell=2):
        spec = next(a for a in M.agvs if a.agv_id == aid)
        runner = self.runner_type(self.node_type(self.vehicle_type(spec, M, dwell_sec=dwell, handling_mode="explicit")),
                                  "127.0.0.1", self.port)
        self.runners.append(runner)
        runner.start()
        self.wait_state(lambda s: s["serialNumber"] == aid)
        return runner

    def publish(self, runner, body, leaf="order"):
        body = dict(body, serialNumber=runner.node.agv_id)
        self.peer.publish(f"uagv/v2/ontrack/{runner.node.agv_id}/{leaf}", json.dumps(body), qos=1).wait_for_publish(2)

    def cancel(self, runner, aid="cancel"):
        self.publish(runner, {"actions": [{"actionId": aid, "actionType": "cancelOrder", "blockingType": "HARD"}]}, "instantActions")

    def wait_state(self, predicate, timeout=12):
        end = time.monotonic()+timeout
        while time.monotonic() < end:
            try:
                topic, body = self.messages.get(timeout=.1)
            except queue.Empty:
                continue
            self.seen.append((topic, body))
            if topic.endswith("/state") and predicate(body):
                return body
        self.fail("기대 state 미수신")

    @staticmethod
    def done(s, aid, status="FINISHED"):
        return any(a["actionId"] == aid and a["actionStatus"] == status for a in s["actionStates"])

    def test_disconnect_recovery_cancel_then_another_robot(self):
        old = self.robot()
        self.publish(old, cargo())
        self.wait_state(lambda s: s["driving"])
        old.drop()
        position = (old.node.v.x, old.node.v.y)
        time.sleep(.15)
        self.assertEqual(position, (old.node.v.x, old.node.v.y))
        old.recover()
        self.wait_state(lambda s: s["orderId"] == "TASK" and not s["driving"])
        time.sleep(.1)
        self.assertEqual(position, (old.node.v.x, old.node.v.y))
        self.cancel(old)
        stopped = self.wait_state(lambda s: self.done(s, "cancel"))
        self.assertEqual([], stopped["loads"])
        self.assertEqual([], stopped["nodeStates"])
        new = self.robot("AGV-B02")
        self.publish(new, cargo())
        picked = self.wait_state(lambda s: s["serialNumber"] == "AGV-B02" and self.done(s, "pick-1") and bool(s["loads"]))
        self.assertEqual("BODY-1", picked["loads"][0]["loadId"])
        self.assertEqual([], old.node.v.loads)

    def test_real_broker_disconnect_also_freezes_until_cancel(self):
        runner = self.robot()
        self.publish(runner, cargo())
        self.wait_state(lambda s: s["driving"])
        self.broker.terminate()
        self.broker.wait(5)
        self.broker = None
        end = time.monotonic()+3
        while runner.connected and time.monotonic() < end:
            time.sleep(.01)
        self.assertFalse(runner.connected)
        position = (runner.node.v.x, runner.node.v.y)
        time.sleep(.1)
        self.assertEqual(position, (runner.node.v.x, runner.node.v.y))
        self.start_broker()
        self.assertTrue(self.subscribed.wait(5))
        self.wait_state(lambda s: s["orderId"] == "TASK" and not s["driving"])
        self.assertEqual(position, (runner.node.v.x, runner.node.v.y))
        self.cancel(runner)
        self.wait_state(lambda s: self.done(s, "cancel"))

    def test_horizon_s4_replacement_and_pick_drop_wire_states(self):
        runner = self.robot()
        runner.node.v.handling_mode = 'auto'  # FMS default: HARD actions + horizon switch automatically.
        first = cargo(cut=1)
        self.publish(runner, first)
        anchor = first["nodes"][1]
        self.wait_state(lambda s: s["lastNodeId"] == anchor["nodeId"] and not s["driving"])
        path = join(shortest_path(M, anchor["nodeId"], "D_BF"), shortest_path(M, "D_BF", "D_S4"))
        updated = vda_order("AGV-B01", "TASK", path)
        updated["orderUpdateId"] = 1
        for item in updated["nodes"]+updated["edges"]:
            item["sequenceId"] += anchor["sequenceId"]
        updated["nodes"][path.index("D_BF")]["actions"] = [handling("pick", "pick-1")]
        updated["nodes"][-1]["actions"] = [handling("drop", "drop-s4")]
        self.publish(runner, updated)
        picked = self.wait_state(lambda s: self.done(s, "pick-1") and bool(s["loads"]))
        self.assertEqual(1, picked["orderUpdateId"])
        dropped = self.wait_state(lambda s: self.done(s, "drop-s4"))
        self.assertEqual("D_S4", dropped["lastNodeId"])
        self.assertEqual([], dropped["loads"])

    def test_two_robots_wait_for_distinct_base_grants(self):
        first, second = self.robot(), self.robot("AGV-B02")
        a, b = cargo("FIRST", cut=2), cargo("SECOND", cut=0)
        self.publish(second, b)
        self.wait_state(lambda s: s["serialNumber"] == "AGV-B02" and s["orderId"] == "SECOND")
        self.publish(first, a)
        self.wait_state(lambda s: s["serialNumber"] == "AGV-B01" and s["lastNodeId"] == a["nodes"][2]["nodeId"])
        self.assertEqual("D_WB", second.node.v.node)
        self.assertEqual(0, second.node.v.progress)
        released = extension(b)
        for i, n in enumerate(released["nodes"]):
            n["released"] = i <= 2
        for i, e in enumerate(released["edges"]):
            e["released"] = i < 2
        self.publish(second, released)
        self.wait_state(lambda s: s["serialNumber"] == "AGV-B02" and s["lastNodeId"] == b["nodes"][2]["nodeId"])

    def test_action_failure_and_cancel_failure_never_add_a_load(self):
        runner = self.robot()
        self.cancel(runner, "no-order")
        s = self.wait_state(lambda s: self.done(s, "no-order", "FAILED"))
        self.assertEqual([], s["loads"])
        bad = vda_order("AGV-B01", "BAD", ["D_WB"])
        bad["nodes"][0]["actions"] = [handling("drop", "missing-load")]
        self.publish(runner, bad)
        failed = self.wait_state(lambda s: self.done(s, "missing-load", "FAILED"))
        self.assertEqual([], failed["loads"])
        self.assertTrue(failed["errors"])

    def test_auto_cell_drop_then_bf_pickup_reports_the_real_pickup(self):
        runner = self.robot(dwell=.2)
        runner.node.v.handling_mode = 'auto'
        first = cargo('FIRST-LEGACY', cell='D_S4')
        for n in first['nodes']:
            n['actions'] = []
        self.publish(runner, first)
        self.wait_state(lambda s: s['orderId'] == 'FIRST-LEGACY' and s['lastNodeId'] == 'D_S4'
                        and not s['loads'] and not s['nodeStates'])
        path = join(shortest_path(M, 'D_S4', 'D_BF'), shortest_path(M, 'D_BF', 'D_Q1'))
        data = vda_order('AGV-B01', 'SECOND-LEGACY', path)
        self.publish(runner, data)
        picked = self.wait_state(lambda s: s['orderId'] == 'SECOND-LEGACY' and bool(s['loads']))
        self.assertEqual('D_BF', picked['lastNodeId'])
        self.assertEqual('SECOND-LEGACY', picked['loads'][0]['loadId'])
        self.wait_state(lambda s: s['orderId'] == 'SECOND-LEGACY' and s['lastNodeId'] == 'D_Q1'
                        and not s['loads'] and not s['nodeStates'])

    def test_auto_horizon_update_resumes_on_one_x_wall_tick(self):
        self.tick_interval = .1
        self.sim_tick = .1
        runner = self.robot()
        runner.node.v.handling_mode = 'auto'
        first = cargo('AUTO-HORIZON', cut=0)
        self.publish(runner, first)
        self.wait_state(lambda s: s['orderId'] == 'AUTO-HORIZON' and not s['driving'])
        self.assertTrue(runner.node.v.explicit_handling)
        time.sleep(.15)
        self.assertEqual(0, runner.node.v.progress)
        update = extension(first)
        for n in update['nodes']:
            n['released'] = n['sequenceId'] <= 2
        for e in update['edges']:
            e['released'] = e['sequenceId'] <= 1
        before = time.perf_counter()
        self.publish(runner, update)
        end = time.monotonic()+2
        moved = False
        while time.monotonic() < end:
            with runner.lock:
                moved = runner.node.v.progress > 0
            if moved:
                break
            time.sleep(.002)
        movement_ms = (time.perf_counter()-before)*1000
        self.assertTrue(moved, 'no movement after the released update')
        self.wait_state(lambda s: s['orderId'] == 'AUTO-HORIZON' and s['orderUpdateId'] == 1 and s['driving'])
        elapsed_ms = (time.perf_counter()-before)*1000
        self.assertGreater(runner.node.v.progress, 0)
        self.assertLess(elapsed_ms, 2000, 'local test bound, not a production SLA')
        print('AUTO_HORIZON_PUBLISH_TO_MOVEMENT_MS=%.3f; PUBLISH_TO_DRIVING_STATE_MS=%.3f '
              '(localhost, tick=0.1s, scale=1)' % (movement_ms, elapsed_ms), flush=True)

    def test_legacy_zero_dwell_reports_pickup_departure_and_drop_in_order(self):
        runner = self.robot(dwell=0)
        runner.node.v.handling_mode = 'auto'
        first = cargo('ZERO-BF', cell='D_S4')
        for n in first['nodes']:
            n['actions'] = []
        self.publish(runner, first)
        self.wait_state(lambda s: s['orderId'] == 'ZERO-BF' and s['lastNodeId'] == 'D_BF'
                        and not s['driving'] and bool(s['nodeStates']))
        self.wait_state(lambda s: s['orderId'] == 'ZERO-BF' and s['lastNodeId'] == 'D_BF'
                        and s['driving'] and bool(s['loads']))
        self.wait_state(lambda s: s['orderId'] == 'ZERO-BF' and s['lastNodeId'] == 'D_S4'
                        and not s['driving'] and bool(s['loads']))
        self.wait_state(lambda s: s['orderId'] == 'ZERO-BF' and s['lastNodeId'] == 'D_S4'
                        and not s['loads'] and not s['nodeStates'])
        second = vda_order('AGV-B01', 'ZERO-L2', shortest_path(M, 'D_S4', 'D_Q1'))
        self.publish(runner, second)
        # The source is the initial node: pickup completion must remain visible after the order ACK.
        self.wait_state(lambda s: s['orderId'] == 'ZERO-L2' and s['lastNodeId'] == 'D_S4'
                        and not s['driving'] and bool(s['loads']))
        self.wait_state(lambda s: s['orderId'] == 'ZERO-L2' and s['lastNodeId'] == 'D_S4'
                        and s['driving'] and bool(s['loads']))
        self.wait_state(lambda s: s['orderId'] == 'ZERO-L2' and s['lastNodeId'] == 'D_Q1'
                        and not s['driving'] and bool(s['loads']))
        self.wait_state(lambda s: s['orderId'] == 'ZERO-L2' and s['lastNodeId'] == 'D_Q1'
                        and not s['loads'] and not s['nodeStates'])


if __name__ == "__main__":
    unittest.main()
