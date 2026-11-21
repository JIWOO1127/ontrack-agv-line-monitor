import importlib.util
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from production.checkpoint import Checkpoint, CheckpointError
from production.factory import Factory
from production.node import ProductionNode, PLAN_TOPIC
from production.opcua_events import EventBuffer
from production.test_node import M, START, plan_msg


@unittest.skipUnless(importlib.util.find_spec("asyncua") is not None,
                     "asyncua 없음: requirements-opcua.txt 설치 후 checkpoint 런타임 시험 실행")
class CheckpointRuntimeTest(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        from production.opcua_runtime import OpcUaRunner
        self.tmp=tempfile.TemporaryDirectory();self.addCleanup(self.tmp.cleanup)
        self.path=Path(self.tmp.name)/'state.json';self.checkpoint=Checkpoint(self.path)
        self.node=ProductionNode(Factory(M,START));self.messages=[(PLAN_TOPIC,plan_msg())]
        test=self
        class Input:
            def drain(self):
                out,test.messages=test.messages,[]
                return out
        class Server:
            def __init__(self):
                self.events=EventBuffer();self.revisions={'Factory':1};self.calls=[]
            async def update(self,snapshot,**kwargs):
                fresh=ProductionNode(Factory(M,START));store=Checkpoint(test.path)
                test.assertTrue(store.restore(fresh))
                test.assertEqual(1,len(fresh.f.bodies))
                test.assertGreater(store.events.last_seq,0)
                test.assertIn('observed_at',kwargs)
                self.calls.append('update')
            async def append_events(self,events,start):
                self.events=self.events.prepare(events,start);self.calls.append('events')
            async def heartbeat(self,dt):self.calls.append('heartbeat')
        self.server=Server();self.runner=OpcUaRunner(self.node,Input(),checkpoint=self.checkpoint)

    async def test_durable_state_and_event_ids_exist_before_external_publication(self):
        await self.runner.step(self.server,1)
        self.assertEqual(['update','events','heartbeat'],self.server.calls)
        fresh=ProductionNode(Factory(M,START));store=Checkpoint(self.path);store.restore(fresh)
        self.assertEqual(self.server.events,store.events)

    async def test_disk_failure_never_exposes_uncommitted_state_or_events(self):
        with patch.object(self.checkpoint,'save',side_effect=CheckpointError('disk full')):
            with self.assertRaises(CheckpointError):await self.runner.step(self.server,1)
        self.assertEqual([],self.server.calls)

    async def test_crash_after_commit_before_publish_can_recover_pending_events(self):
        with patch.object(self.server,'update',side_effect=OSError('process interrupted')):
            with self.assertRaises(OSError):await self.runner.step(self.server,1)
        fresh=ProductionNode(Factory(M,START));store=Checkpoint(self.path);store.restore(fresh)
        self.assertEqual(1,len(fresh.f.bodies));self.assertGreater(store.events.last_seq,0)
        before=list(store.events.rows)
        # No new domain transitions are generated solely by loading the file.
        self.assertEqual([],fresh.f.events)
        self.assertEqual(before,store.events.rows)
