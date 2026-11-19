"""Legacy states must retain handling boundaries even within a large scaled tick."""
import json
import unittest

from agv.helpers import shortest_path, vda_order
from agv.test_auto_pickup import robot, deliver


def states(messages):
    return [json.loads(m[1]) for m in messages if m[0].endswith('/state')]


class LegacyStatesTest(unittest.TestCase):
    def assert_handling_sequence(self, records, pickup, destination):
        predicates = [
            lambda s: s['lastNodeId'] == pickup and not s['driving'] and bool(s['nodeStates']),
            lambda s: s['lastNodeId'] == pickup and bool(s['loads']) and s['driving'],
            lambda s: s['lastNodeId'] == destination and bool(s['loads']) and not s['driving'],
            lambda s: s['lastNodeId'] == destination and not s['loads'] and not s['nodeStates'],
        ]
        position = 0
        for predicate in predicates:
            while position < len(records) and not predicate(records[position]):
                position += 1
            self.assertLess(position, len(records), 'missing ordered handling boundary')
            position += 1
        ids = [s['headerId'] for s in records]
        self.assertEqual(sorted(set(ids)), ids)
        self.assertTrue(all(s['actionStates'] == [] for s in records))

    def test_large_tick_preserves_bf_pickup_and_drop_boundaries(self):
        n = robot('D_S4')
        n.v.dwell_sec = 0
        deliver(n, 'D_BF', 'D_S2')
        records = [json.loads(n.state_message()[1])] + states(n.tick(1000, wall_dt=.1))
        self.assert_handling_sequence(records, 'D_BF', 'D_S2')

    def test_source_at_current_cell_preserves_pick_departure_and_drop(self):
        n = robot('D_S1')
        n.v.dwell_sec = 0
        deliver(n, 'D_S1', 'D_Q1')
        records = [json.loads(n.state_message()[1])] + states(n.tick(1000, wall_dt=.1))
        self.assert_handling_sequence(records, 'D_S1', 'D_Q1')

    def test_five_x_wall_clock_keeps_one_second_handling_visible(self):
        n = robot('D_S1')
        n.v.dwell_sec = 5
        deliver(n, 'D_S1', 'D_Q1')
        records = [json.loads(n.state_message()[1])]
        for _ in range(2000):
            records.extend(states(n.tick(.5, wall_dt=.1)))
            if n.v.phase.value == 'DONE':
                break
        self.assert_handling_sequence(records, 'D_S1', 'D_Q1')

    def test_empty_reposition_does_not_invent_loads_or_actions(self):
        n = robot('D_S1')
        data = vda_order(n.agv_id, 'CHG-EMPTY', shortest_path(n.v.master, 'D_S1', 'D_CHB1'))
        n.on_message(n.topic_order, json.dumps(data))
        records = states(n.tick(1000, wall_dt=.1))
        self.assertTrue(all(not s['loads'] and not s['actionStates'] for s in records))


if __name__ == '__main__':
    unittest.main()
