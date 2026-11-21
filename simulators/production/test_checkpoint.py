import copy
import json
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch
from datetime import datetime, timezone

from common import masterdata
from production.factory import Factory
from production.node import ProductionNode, PLAN_TOPIC, FMS_TASK_TOPIC
from production.opcua_events import EventBuffer
from production.checkpoint import Checkpoint, CheckpointError

M = masterdata.load()
START = datetime(2026, 11, 21, tzinfo=timezone.utc)


class CheckpointTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.path = Path(self.tmp.name)/'state.json'
        self.store = Checkpoint(self.path)

    def node(self, master=M):
        return ProductionNode(Factory(master, START, seed=42))

    def planned(self, qty=1):
        n=self.node()
        n.on_message(PLAN_TOPIC,json.dumps({'plan_id':'RECOVERY','version':1,'items':[{'seq':1,'spec':'CARGO','qty':qty}]}))
        return n

    def save(self,n,buffer=None):
        self.store.save(n,buffer or EventBuffer(),revision_floor=12)

    def test_m1_progress_identity_remaining_and_queued_units_restore(self):
        n=self.planned(2);n.advance(12,12)
        before=copy.deepcopy(n.f.observation_snapshot());body=next(iter(n.f.bodies.values()))
        left=body.left;self.save(n)
        fresh=self.node();self.assertTrue(Checkpoint(self.path).restore(fresh))
        self.assertEqual(before,fresh.f.observation_snapshot())
        self.assertIs(fresh.f.bodies[body.body_no],fresh.f.occupancy['M1'][0])
        fresh.advance(1,1);self.assertAlmostEqual(left-1,fresh.f.bodies[body.body_no].left)
        self.assertEqual(2,len(fresh.f.queue)+len(fresh.f.registered_units))

    def test_bf_state_restores_but_automatic_run_requires_fms_reconciliation(self):
        n=self.planned(2);n.advance(800,800);self.assertTrue(n.f.occupancy.get('BF'))
        ids=[b.body_no for b in n.f.occupancy['BF']];self.save(n)
        store=Checkpoint(self.path);fresh=self.node();store.restore(fresh)
        self.assertEqual(ids,[b.body_no for b in fresh.f.occupancy['BF']])
        with self.assertRaisesRegex(CheckpointError,'FMS'):store.ensure_local_resume_safe(fresh)

    def test_duplicate_plan_and_body_counter_are_preserved(self):
        n=self.planned(2);n.advance(1,1);self.save(n)
        fresh=self.node();Checkpoint(self.path).restore(fresh)
        self.assertFalse(fresh.f.apply_plan('RECOVERY',1,[{'seq':1,'spec':'CARGO','qty':2}]))
        fresh.advance(124,124)
        self.assertEqual(2,len(fresh.f.bodies));self.assertEqual(2,len(set(fresh.f.bodies)))
        self.assertEqual(2,max(fresh.f.counter.values()))

    def test_task_dedup_stock_fault_and_random_state_restore(self):
        n=self.planned();n.advance(700,700);b=next(iter(n.f.bodies))
        pick={'type':'BODY_TRANSFER','task_id':'T-L1','status':'TO_DROPOFF','body_no':b,'leg':1}
        delivery={**pick,'status':'COMPLETED','to_station':'ST-S2-N'}
        n.on_message(FMS_TASK_TOPIC,json.dumps(pick));n.on_message(FMS_TASK_TOPIC,json.dumps(delivery))
        n.f.inject_fault('S2-EQ1');stock=dict(n.f.stock);self.save(n)
        fresh=self.node();Checkpoint(self.path).restore(fresh)
        self.assertEqual(n.seen_task_status,fresh.seen_task_status)
        fresh.on_message(FMS_TASK_TOPIC,json.dumps(delivery));self.assertEqual(stock,fresh.f.stock)
        self.assertEqual(n.f.faults,fresh.f.faults)
        self.assertEqual(n.f.rng.random(),fresh.f.rng.random())

    def test_event_stream_keeps_run_seq_and_ids(self):
        n=self.planned();events=n.advance(1,1);buffer=EventBuffer().prepare(events,START)
        self.save(n,buffer);store=Checkpoint(self.path);store.restore(self.node())
        self.assertEqual(buffer,store.events);self.assertEqual(12,store.revision_floor)

    def test_first_start_missing_file_is_allowed(self):
        self.assertFalse(self.store.restore(self.node()))

    def test_corrupt_file_fails_without_overwriting_it(self):
        self.path.write_text('{broken',encoding='utf8')
        with self.assertRaises(CheckpointError):self.store.restore(self.node())
        self.assertEqual('{broken',self.path.read_text(encoding='utf8'))

    def test_version_and_checksum_tampering_are_rejected(self):
        n=self.planned();n.advance(1,1);self.save(n)
        original=self.path.read_text(encoding='utf8');data=json.loads(original)
        data['version']=999;self.path.write_text(json.dumps(data),encoding='utf8')
        with self.assertRaises(CheckpointError):self.store.restore(self.node())
        data=json.loads(original);data['sha256']='0'*64;self.path.write_text(json.dumps(data),encoding='utf8')
        with self.assertRaises(CheckpointError):self.store.restore(self.node())

    def test_master_and_runtime_options_mismatch_are_rejected(self):
        self.save(self.planned())
        master=copy.deepcopy(M);master.zones['M1']=__import__('dataclasses').replace(master.zones['M1'],cycle_sec=5)
        with self.assertRaisesRegex(CheckpointError,'기준정보'):self.store.restore(self.node(master))
        changed=self.node();changed.f.ng_rate=.5
        with self.assertRaisesRegex(CheckpointError,'옵션'):self.store.restore(changed)

    def test_failed_atomic_replace_preserves_previous_checkpoint(self):
        n=self.planned();n.advance(1,1);self.save(n);before=self.path.read_bytes();n.advance(1,1)
        with patch('production.checkpoint.os.replace',side_effect=OSError('disk failure')):
            with self.assertRaises(CheckpointError):self.save(n)
        self.assertEqual(before,self.path.read_bytes())

    def test_old_physical_run_not_restored_as_fresh_input(self):
        n=self.node();n.physical_status['S1-PLC1']=('RUN',0);self.save(n)
        fresh=self.node();Checkpoint(self.path).restore(fresh)
        self.assertIn('S1-PLC1',fresh.f.external_stops)
        self.assertNotEqual('RUN',fresh.physical_status['S1-PLC1'][0])

    def test_unsupported_scheduled_callbacks_are_rejected(self):
        n=self.node();n.f.at(50,lambda:None)
        with self.assertRaisesRegex(CheckpointError,'예약'):self.save(n)

    def test_checkpoint_has_single_process_writer_lock(self):
        with Checkpoint(self.path):
            with self.assertRaises(CheckpointError):
                with Checkpoint(self.path):
                    self.fail('second writer accepted')
        with Checkpoint(self.path):
            pass

    def test_late_physical_run_is_ignored_until_new_fresh_signal(self):
        n=self.node();n.physical_status['S1-PLC1']=('RUN',0);self.save(n)
        fresh=self.node();store=Checkpoint(self.path);store.restore(fresh)
        topic='ontrack/v1/equip/S1-PLC1/status'
        data={'equip_id':'S1-PLC1','state':'RUN','msg_id':'old','ts':START.isoformat()}
        store.accept_input(fresh,topic,json.dumps(data));self.assertIn('S1-PLC1',fresh.f.external_stops)
        data['ts']=datetime.now(timezone.utc).isoformat();data['msg_id']='fresh'
        store.accept_input(fresh,topic,json.dumps(data));self.assertNotIn('S1-PLC1',fresh.f.external_stops)

    def test_fms_transit_restores_state_but_never_auto_restarts_transport(self):
        n=self.planned();n.advance(700,700);body=next(iter(n.f.bodies))
        n.on_message(FMS_TASK_TOPIC,json.dumps({'task_id':'T-L1','status':'TO_DROPOFF','body_no':body,'leg':1}))
        self.save(n);store=Checkpoint(self.path);fresh=self.node();store.restore(fresh)
        self.assertEqual('TRANSIT',fresh.f.bodies[body].state)
        with self.assertRaisesRegex(CheckpointError,'FMS'):store.ensure_local_resume_safe(fresh)
