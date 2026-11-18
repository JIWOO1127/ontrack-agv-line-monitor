import json
import unittest
from production.factory import Body
from production.test_node import make, FMS_TASK_TOPIC

PLC = 'ontrack/v1/equip/S1-PLC1/status'
INV = 'ontrack/v1/equip/Q-CV1/status'


def status(node, topic=PLC, state='RUN', **changes):
    data = dict(msg_id='physical-1', ts='2026-11-18T18:00:00+09:00',
                equip_id=topic.split('/')[-2], state=state, alarm_code=None)
    node.on_message(topic, json.dumps(data | changes))


def body(node, zone, ident='BODY-1'):
    b = Body(ident, 'CARGO' if zone == 'S2' else 'PASSENGER', 'P', 1)
    node.f.bodies[ident] = b
    node.f._enter(b, zone)
    return b


class PhysicalInputTest(unittest.TestCase):
    def test_subscribes_only_to_two_physical_sources_plus_existing_inputs(self):
        n = make()
        self.assertEqual({'ontrack/v1/plan/released', FMS_TASK_TOPIC, PLC, INV}, set(n.subscriptions))

    def test_never_received_is_normal(self):
        n = make()
        b = body(n, 'S1')
        left = b.left
        n.advance(8, 8)
        self.assertEqual(left-8, b.left)

    def test_stop_fault_freeze_only_s1_and_resume_remaining_without_judgment(self):
        for value in ['STOP', 'FAULT']:
            n = make()
            a, other = body(n,'S1'), body(n,'S2','BODY-2')
            n.f.drain()
            a_left, other_left = a.left, other.left
            status(n, state=value)
            n.advance(3, 3)
            self.assertEqual(a_left, a.left)
            self.assertEqual(other_left-3, other.left)
            self.assertFalse(any(getattr(e,'body_no',None)==a.body_no and getattr(e,'result',None)
                                 for e in n.f.drain()))
            status(n, state='RUN')
            n.advance(1, 1)
            self.assertEqual(a_left-1, a.left)
            self.assertEqual(1, a.attempt)

    def test_inspection_stop_freezes_q1_q2_q3_but_not_main_or_cells(self):
        n = make()
        bs = [body(n,z,f'BODY-{z}') for z in ['Q1','Q2','Q3','M2','S2']]
        before = [b.left for b in bs]
        status(n, topic=INV, state='STOP')
        n.advance(1,1)
        self.assertEqual(before[:3], [b.left for b in bs[:3]])
        self.assertEqual([v-1 for v in before[3:]], [b.left for b in bs[3:]])
        status(n, topic=INV, state='RUN')
        n.advance(1,1)
        self.assertEqual([v-1 for v in before[:3]], [b.left for b in bs[:3]])

    def test_arrival_during_stop_waits_without_start_or_kit_consumption(self):
        n = make()
        status(n,state='STOP')
        old = n.f.stock['S1','KIT-S1']
        b = body(n,'S1')
        self.assertEqual('WAIT_EQUIPMENT', b.state)
        self.assertEqual(old, n.f.stock['S1','KIT-S1'])
        status(n,state='RUN')
        n.advance(.1,.1)
        self.assertEqual('PROCESSING',b.state)
        self.assertEqual(old-1,n.f.stock['S1','KIT-S1'])

    def test_stale_uses_wall_time_and_stops_at_five_seconds(self):
        n = make()
        b = body(n,'S1')
        left = b.left
        status(n)
        n.advance(10,10)
        self.assertEqual(left-5,b.left)
        status(n)
        n.advance(1,1)
        self.assertEqual(left-6,b.left)

    def test_s1_idle_runs_and_invalid_input_does_not_refresh_timeout(self):
        n = make()
        b = body(n,'S1')
        left = b.left
        status(n,state='IDLE')
        n.advance(4,4)
        for bad in [dict(state='bad'),dict(equip_id='Q-CV1'),dict(ts='not-a-time'),dict(msg_id=None)]:
            status(n,**bad)
        self.assertEqual(4,len(n.ignored))
        n.advance(2,2)
        self.assertEqual(left-5,b.left)

    def test_no_fake_physical_output_or_other_equipment_subscription(self):
        n=make()
        status(n,state='FAULT')
        output=n.initial_messages()+n.tick(1,1)
        self.assertFalse(any(t.startswith('ontrack/v1/equip/S1-PLC1/') or
                             t.startswith('ontrack/v1/equip/Q-CV1/') for t,*_ in output))
        n.on_message('ontrack/v1/equip/S2-EQ1/status',json.dumps({'state':'FAULT'}))
        self.assertFalse(n.f._halted('S2'))

    def test_timeout_is_not_scaled_with_simulation_time(self):
        n=make()
        b=body(n,'S1')
        left=b.left
        status(n)
        n.advance(60,6)
        self.assertEqual(left-50,b.left)
        self.assertTrue(n.f._halted('S1'))

    def test_source_timeouts_are_independent_and_valid_refresh_keeps_running(self):
        n=make()
        status(n)
        n.advance(4,4)
        status(n,topic=INV)
        n.advance(2,2)
        self.assertTrue(n.f._halted('S1'))
        self.assertFalse(n.f._halted('Q1'))
        status(n)
        n.advance(1,1)
        self.assertFalse(n.f._halted('S1'))

    def test_waiting_fault_does_not_emit_judgment_even_after_cycle_duration(self):
        n=make()
        b=body(n,'S1')
        n.f.drain()
        status(n,state='FAULT')
        events=n.advance(b.left+10,b.left+10)
        self.assertFalse(any(getattr(e,'result',None) for e in events))
        self.assertEqual('PROCESSING',b.state)
