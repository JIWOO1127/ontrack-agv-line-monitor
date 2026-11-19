"""Legacy FMS orders: current position -> pickup -> final drop, without actions."""
import json
import unittest

from agv.helpers import join, shortest_path, vda_order
from agv.node import AgvNode, FMS_TASK_TOPIC
from agv.vehicle import AgvVehicle, Phase
from common import masterdata

M = masterdata.load()


def robot(start, kind='차체'):
    spec = next(a for a in M.agvs if a.agv_kind == kind)
    vehicle = AgvVehicle(spec, M, dwell_sec=.2)
    vehicle.node = start
    vehicle.x, vehicle.y = M.nodes[start].x, M.nodes[start].y
    return AgvNode(vehicle)


def deliver(node, pickup, destination, oid='TASK'):
    path = join(shortest_path(M, node.v.node, pickup), shortest_path(M, pickup, destination))
    data = vda_order(node.agv_id, oid, path)
    node.on_message(FMS_TASK_TOPIC, json.dumps({'task_id': oid, 'body_no': 'BODY-1'}))
    node.on_message(node.topic_order, json.dumps(data))
    return data


class AutoPickupTest(unittest.TestCase):
    def assert_pick_and_drop(self, node, pickup, destination):
        seen_pick = False
        for _ in range(20000):
            node.tick(.1)
            if node.v.loads and not seen_pick:
                self.assertEqual(pickup, node.v.node)
                seen_pick = True
            if node.v.phase == Phase.DONE:
                break
        self.assertTrue(seen_pick)
        self.assertEqual(Phase.DONE, node.v.phase)
        self.assertEqual(destination, node.v.node)
        self.assertEqual([], node.v.loads)

    def test_cell_departure_does_not_pick_before_bf_for_all_cells(self):
        for start in ('D_S1', 'D_S2', 'D_S3', 'D_S4'):
            with self.subTest(start=start):
                node = robot(start)
                deliver(node, 'D_BF', 'D_Q1')
                self.assertNotEqual('pick', node.v.dwell_kind)
                self.assertEqual([], node.v.loads)
                self.assert_pick_and_drop(node, 'D_BF', 'D_Q1')

    def test_cell_departure_to_bf_then_another_cell(self):
        node = robot('D_S4')
        deliver(node, 'D_BF', 'D_S1')
        self.assertNotEqual('pick', node.v.dwell_kind)
        self.assert_pick_and_drop(node, 'D_BF', 'D_S1')

    def test_cell_to_other_cell_pickup_then_inspection(self):
        node = robot('D_S4')
        deliver(node, 'D_S1', 'D_Q1')
        self.assertNotEqual('pick', node.v.dwell_kind)
        self.assert_pick_and_drop(node, 'D_S1', 'D_Q1')

    def test_leg2_picks_at_start_when_start_is_the_pickup(self):
        node = robot('D_S1')
        deliver(node, 'D_S1', 'D_Q1')
        self.assertEqual('pick', node.v.dwell_kind)
        self.assert_pick_and_drop(node, 'D_S1', 'D_Q1')

    def test_part_vehicle_only_picks_at_kit_source(self):
        node = robot('D_S2S', '부품')
        deliver(node, 'D_KT', 'D_S1S', 'KIT-TASK')
        self.assert_pick_and_drop(node, 'D_KT', 'D_S1S')

    def test_reposition_from_cell_to_charger_does_not_pick_a_body(self):
        node = robot('D_S4')
        data = vda_order(node.agv_id, 'CHG-1', shortest_path(M, 'D_S4', 'D_CHB1'))
        node.on_message(node.topic_order, json.dumps(data))
        self.assertNotEqual('pick', node.v.dwell_kind)
        for _ in range(20000):
            node.tick(.1)
            self.assertEqual([], node.v.loads)
            if node.v.phase == Phase.DONE:
                break
        self.assertEqual('D_CHB1', node.v.node)
        node.tick(1)
        self.assertTrue(node.v.charging)


if __name__ == '__main__':
    unittest.main()
