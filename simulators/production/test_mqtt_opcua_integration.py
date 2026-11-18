"""환경변수 MOSQUITTO_EXE가 있으면 격리 로컬 브로커를 띄우는 실제 통신 시험."""
import asyncio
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
from dataclasses import replace
from datetime import datetime, timezone

from common import masterdata
from production.factory import Factory
from production.node import ProductionNode, PLAN_TOPIC, FMS_TASK_TOPIC

BROKER = os.environ.get("MOSQUITTO_EXE") or shutil.which("mosquitto")
HAS_DEPS = importlib.util.find_spec("asyncua") is not None and importlib.util.find_spec("paho") is not None


def free_port():
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        return sock.getsockname()[1]


@unittest.skipUnless(BROKER and Path(BROKER).is_file() and HAS_DEPS,
                     "MOSQUITTO_EXE와 requirements.txt/requirements-opcua.txt 필요")
class MqttOpcUaIntegrationTest(unittest.IsolatedAsyncioTestCase):
    async def test_real_mqtt_inputs_opcua_outputs_no_direct_production_publish(self):
        import paho.mqtt.client as mqtt
        from asyncua import Client
        from production.opcua_state import NAMESPACE_URI
        from production.opcua_probe import read_events, read_equipment
        from production.opcua_runtime import MqttInput, OpcUaRunner
        broker_port, ua_port = free_port(), free_port()
        seen, subscribed = queue.Queue(), threading.Event()
        monitor = mqtt.Client(mqtt.CallbackAPIVersion.VERSION2, client_id="stage3-test-monitor", clean_session=True)
        def connected(client, userdata, flags, reason_code, properties):
            if not reason_code.is_failure:
                client.subscribe("ontrack/v1/#", qos=1)
        monitor.on_connect = connected
        monitor.on_subscribe = lambda *args: subscribed.set()
        monitor.on_message = lambda c, u, m: seen.put((m.topic, bytes(m.payload)))
        stop, runner_task = threading.Event(), None
        with tempfile.TemporaryDirectory(prefix="ontrack-mqtt-") as directory:
            config = Path(directory) / "mosquitto.conf"
            config.write_text(f"listener {broker_port} 127.0.0.1\nallow_anonymous true\npersistence false\n", encoding="utf-8")
            process = subprocess.Popen([str(BROKER), "-c", str(config)], stdout=subprocess.DEVNULL,
                                       stderr=subprocess.DEVNULL,
                                       creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
            try:
                for _ in range(100):
                    if process.poll() is not None:
                        self.fail("격리 Mosquitto가 시작되지 않았다")
                    try:
                        with socket.create_connection(("127.0.0.1", broker_port), timeout=0.1):
                            break
                    except OSError:
                        await asyncio.sleep(0.05)
                monitor.connect_async("127.0.0.1", broker_port)
                monitor.loop_start()
                self.assertTrue(await asyncio.to_thread(subscribed.wait, 5))
                master = masterdata.load()
                # 실제 시간을 배속하지 않고 시험용 cycle 설정만 작게 한다.
                master.zones = {key: replace(zone, cycle_sec=0.2) if zone.cycle_sec is not None else zone
                                for key, zone in master.zones.items()}
                master.zones["S1"] = replace(master.zones["S1"], cycle_sec=1.0)
                factory = Factory(master, datetime.now(timezone.utc))
                node = ProductionNode(factory)
                transport = MqttInput(node.subscriptions, "127.0.0.1", broker_port,
                                      client_id="stage3-test-production")
                endpoint = f"opc.tcp://127.0.0.1:{ua_port}/ontrack/"
                runner = OpcUaRunner(node, transport, endpoint=endpoint)
                runner_task = asyncio.create_task(runner.run(stop))
                await asyncio.wait_for(runner.ready.wait(), 10)
                async def publish(topic, data):
                    info = monitor.publish(topic, json.dumps(data), qos=1, retain=False)
                    await asyncio.to_thread(info.wait_for_publish, 3)
                async with Client(endpoint) as client:
                    idx = await client.get_namespace_index(NAMESPACE_URI)
                    # FMS #86 필드 형식을 실제 MQTT로 전송하고 OPC UA 사건까지 확인한다.
                    supply = {'task_id':'SUP-S2-KIT-S2-1', 'type':'KIT_SUPPLY', 'status':'COMPLETED',
                              'to_station':'ST-S2-S', 'kit_code':'KIT-S2', 'qty':1,
                              'body_no':None, 'plan_id':None, 'plan_seq':None, 'leg':None, 'revision':7}
                    await publish(FMS_TASK_TOPIC, supply)
                    await publish(FMS_TASK_TOPIC, {**supply, 'msg_id':'duplicate', 'revision':8})
                    await publish(PLAN_TOPIC, {"plan_id":"SMOKE", "version":1,
                                  "items":[{"seq":1,"spec":"PASSENGER","qty":1,"priority":0,"planned_start":None}]})
                    batch = None
                    for _ in range(100):
                        batch = await read_events(client, idx)
                        if any(e["body"].get("step_id") == "BF" for e in batch["events"]):
                            break
                        await asyncio.sleep(0.05)
                    else:
                        self.fail("계획 수신 후 BF 사건이 OPC UA로 나오지 않았다")
                    registration = next(e for e in batch["events"] if e["body"].get("event_type") == "BODY_REGISTERED")
                    body = registration["body"]["body_no"]
                    task = {"task_id":"SMOKE-1-1-L1", "body_no":body, "leg":1, "type":"BODY_TRANSFER", "to_station":"ST-S1-N"}
                    await publish(FMS_TASK_TOPIC, {**task, "status":"TO_DROPOFF"})
                    await publish(FMS_TASK_TOPIC, {**task, "status":"COMPLETED"})
                    for _ in range(100):
                        state = await read_equipment(client, idx, "S1-EQ1")
                        if state["current_body_no"] == body:
                            break
                        await asyncio.sleep(0.05)
                    else:
                        self.fail("FMS 픽업/배송 결과가 OPC UA 상태에 반영되지 않았다")
                    await publish("ontrack/v1/equip/S1-PLC1/status", {
                        "msg_id":"plc-stop", "ts":datetime.now(timezone.utc).isoformat(),
                        "equip_id":"S1-PLC1", "state":"STOP"})
                    await publish("ontrack/v1/equip/Q-CV1/status", {
                        "msg_id":"inv-fault", "ts":datetime.now(timezone.utc).isoformat(),
                        "equip_id":"Q-CV1", "state":"FAULT"})
                    for _ in range(100):
                        state = await read_equipment(client, idx, "S1-EQ1")
                        if state['state'] == 'STOP': break
                        await asyncio.sleep(.05)
                    else:
                        self.fail('실물 PLC STOP이 가상 S1에 반영되지 않았다')
                    left = factory.bodies[body].left
                    await asyncio.sleep(.3)
                    self.assertEqual(left, factory.bodies[body].left)
                    state = await read_equipment(client, idx, 'Q1-EQ1')
                    self.assertEqual('STOP', state['state'])
                    await publish('ontrack/v1/equip/S1-PLC1/status', {
                        'msg_id':'plc-run', 'ts':datetime.now(timezone.utc).isoformat(),
                        'equip_id':'S1-PLC1', 'state':'RUN'})
                    for _ in range(100):
                        final = await read_events(client, idx)
                        if any(e["body"].get("step_id") == "S1" and e["body"].get("phase") == "END"
                               for e in final["events"]):
                            break
                        await asyncio.sleep(0.05)
                    else:
                        self.fail("실물 RUN 복구 후 남은 시간으로 S1이 완료되어야 한다")
                    state = await read_equipment(client, idx, "S1-EQ1")
                    supplied = [e['body'] for e in final['events'] if e['body'].get('event_type') == 'KIT_SUPPLIED']
                    self.assertEqual(1, len(supplied))
                    self.assertEqual(('S2-EQ1','KIT-S2',1,7),
                                     tuple(supplied[0][k] for k in ['equip_id','kit_code','qty','stock']))
                    self.assertEqual(7, factory.stock['S2','KIT-S2'])
                    self.assertEqual(body, state["current_body_no"])
                    self.assertEqual("IDLE", state["state"])
                    self.assertEqual({PLAN_TOPIC, FMS_TASK_TOPIC, 'ontrack/v1/equip/S1-PLC1/status',
                                      'ontrack/v1/equip/Q-CV1/status'}, set(transport.subscriptions))
                stop.set()
                await asyncio.wait_for(runner_task, 5)
                runner_task = None
                await asyncio.sleep(0.2)
                messages = []
                while not seen.empty():
                    messages.append(seen.get_nowait())
                self.assertTrue(messages)
                allowed = {PLAN_TOPIC, FMS_TASK_TOPIC, "ontrack/v1/equip/S1-PLC1/status",
                           "ontrack/v1/equip/Q-CV1/status"}
                self.assertTrue(all(topic in allowed for topic, _ in messages), messages)
                self.assertFalse(any(topic == "ontrack/v1/vehicle/event" or topic.startswith("ontrack/v1/line/")
                                     for topic, _ in messages))
            finally:
                stop.set()
                if runner_task is not None:
                    try:
                        await asyncio.wait_for(runner_task, 5)
                    except Exception:
                        runner_task.cancel()
                        await asyncio.gather(runner_task, return_exceptions=True)
                monitor.disconnect()
                await asyncio.to_thread(monitor.loop_stop)
                process.terminate()
                await asyncio.to_thread(process.wait, 5)
