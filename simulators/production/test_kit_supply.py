"""FMS PR #86가 내보내는 KIT_SUPPLY 완료 메시지 수신 회귀."""
import json
import unittest
from production.test_node import make
from production.node import FMS_TASK_TOPIC


def message(**changes):
    data = dict(msg_id='kit-msg-1', task_id='SUP-S2-KIT-S2-1', type='KIT_SUPPLY',
                status='COMPLETED', to_station='ST-S2-S', kit_code='KIT-S2', qty=5,
                body_no=None, plan_id=None, plan_seq=None, unit=None, leg=None, revision=7)
    return data | changes


def send(node, **changes):
    node.on_message(FMS_TASK_TOPIC, json.dumps(message(**changes)))


class KitSupplyTest(unittest.TestCase):
    def test_fms_completed_uses_message_qty_and_reports_one_event(self):
        n = make()
        n.f.stock['S2', 'KIT-S2'] = 3
        send(n)
        self.assertEqual(8, n.f.stock['S2', 'KIT-S2'])
        events = [e for e in n.f.drain() if getattr(e, 'event_type', None) == 'KIT_SUPPLIED']
        self.assertEqual(1, len(events))
        e = events[0]
        self.assertEqual(('S2-EQ1', 'KIT-S2', 5, 8), (e.equip_id, e.kit_code, e.qty, e.stock))

    def test_duplicate_task_status_does_not_double_supply_even_with_new_msg_id(self):
        n = make()
        send(n, qty=1)
        send(n, msg_id='other', revision=8, qty=1)
        self.assertEqual(7, n.f.stock['S2', 'KIT-S2'])
        self.assertEqual(1, len([e for e in n.f.drain() if getattr(e, 'event_type', None) == 'KIT_SUPPLIED']))

    def test_invalid_input_does_not_mutate_or_reserve_key(self):
        cases = [dict(qty=v) for v in [None, 0, -1, True, 1.5, '2', [], {}, 2**31, 2**31-1]] + [
            dict(kit_code=None), dict(kit_code='KIT-S1'), dict(kit_code=[]),
            dict(to_station=None), dict(to_station=[]), dict(to_station='ST-S2-N'),
            dict(to_station='ST-WH'), dict(to_station='missing')]
        for change in cases:
            with self.subTest(change=change):
                n = make()
                old = dict(n.f.stock)
                send(n, **change)
                self.assertEqual(old, n.f.stock)
                self.assertTrue(n.ignored)
                self.assertNotIn(('SUP-S2-KIT-S2-1', 'COMPLETED'), n.seen_task_status)
                send(n, qty=1)
                self.assertEqual(7, n.f.stock['S2', 'KIT-S2'])

    def test_noncompleted_does_not_supply(self):
        for status in ['ASSIGNED', 'TO_PICKUP', 'TO_DROPOFF', 'UNLOADING', 'FAILED', 'CANCELLED']:
            n = make()
            send(n, status=status)
            self.assertEqual(6, n.f.stock['S2', 'KIT-S2'])
            self.assertEqual(set(), n.seen_task_status)

    def test_actual_delivered_qty_is_not_clamped_or_discarded_at_max_stock(self):
        n = make()
        send(n, qty=5)
        self.assertEqual(11, n.f.stock['S2', 'KIT-S2'])

    def test_all_master_inventory_combinations(self):
        for zone, kit in make().f.m.initial_stock:
            n = make()
            old = n.f.stock[zone, kit]
            send(n, to_station=f'ST-{zone}-S', kit_code=kit, qty=1)
            self.assertEqual(old+1, n.f.stock[zone, kit])
            self.assertEqual([], n.ignored)

    def test_failed_factory_call_does_not_reserve_key(self):
        from unittest.mock import patch
        n = make()
        with patch.object(n.f, 'supply_kit', side_effect=ValueError('cannot supply')):
            send(n, qty=1)
        self.assertNotIn(('SUP-S2-KIT-S2-1', 'COMPLETED'), n.seen_task_status)
        self.assertEqual(6, n.f.stock['S2', 'KIT-S2'])
        send(n, qty=1)
        self.assertEqual(7, n.f.stock['S2', 'KIT-S2'])

    def test_factory_validation_happens_before_stock_or_event_mutation(self):
        n = make()
        for args in [('S2','KIT-S1',1), ('M1','KIT-S2',1), ('S2','KIT-S2',True),
                     ('S2','KIT-S2',0), ('S2','KIT-S2',1.2)]:
            old = dict(n.f.stock)
            with self.assertRaises(ValueError): n.f.supply_kit(*args)
            self.assertEqual(old, n.f.stock)
            self.assertEqual([], n.f.drain())


if __name__ == '__main__':
    unittest.main()
