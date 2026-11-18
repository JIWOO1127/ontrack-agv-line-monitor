"""T3-44 연동 확인: 기존 충전 동작을 기록하며 FMS 정책을 구현하지 않는다."""
import json
import unittest

from agv.helpers import shortest_path, vda_order
from agv.node import AgvNode
from agv.vehicle import AgvVehicle, Phase
from common import masterdata

M = masterdata.load()


class ChargeIntegrationTest(unittest.TestCase):
    def make_node(self, kind):
        spec = next(a for a in M.agvs if a.agv_kind == kind)
        return AgvNode(AgvVehicle(spec, M, battery=30))

    def send_charge_order(self, node, station):
        path = shortest_path(M, node.v.node, station.node_id)
        order = vda_order(node.agv_id, 'CHG-' + station.station_id, path)
        node.on_message(node.topic_order, json.dumps(order))
        self.assertEqual(order['orderId'], node.v.order_id)
        self.assertFalse(node.body_of_task)
        self.assertFalse(node.v.errors)

    def test_taskless_chg_order_arrives_and_reports_charging_for_all_chargers(self):
        for station in M.stations.values():
            if station.station_type != '충전':
                continue
            with self.subTest(station=station.station_id):
                node = self.make_node(station.agv_kind)
                self.send_charge_order(node, station)
                for _ in range(10000):
                    node.v.advance(0.1)
                    if node.v.phase == Phase.DONE:
                        break
                self.assertEqual(Phase.DONE, node.v.phase)
                self.assertEqual(station.node_id, node.v.node)
                before = node.v.battery
                node.v.advance(10)
                state = json.loads(node.state_message()[1])
                self.assertGreater(node.v.battery, before)
                self.assertTrue(state['batteryState']['charging'])
                self.assertFalse(state['driving'])
                self.assertFalse(state['loads'])

    def test_disconnection_at_completed_charger_continues_charging(self):
        node = self.make_node('차체')
        station = M.stations['ST-CHB-1']
        self.send_charge_order(node, station)
        node.v.advance(1000)
        self.assertEqual(Phase.DONE, node.v.phase)
        node.v.battery = 30
        node.v.transport_disconnected()
        node.v.advance(10)
        self.assertGreater(node.v.battery, 30)
        self.assertTrue(node.v.charging)
        self.assertFalse(node.v.recovery_required)
        node.v.transport_connected()
        before = node.v.battery
        node.v.advance(10)
        self.assertGreater(node.v.battery, before)
        self.assertTrue(json.loads(node.state_message()[1])['batteryState']['charging'])

    def test_disconnection_en_route_freezes_and_reconnect_does_not_resume(self):
        node = self.make_node('차체')
        self.send_charge_order(node, M.stations['ST-CHB-1'])
        node.v.advance(0.1)
        position = (node.v.x, node.v.y, node.v.node, node.v.progress)
        node.v.transport_disconnected()
        node.v.advance(10)
        self.assertEqual(position, (node.v.x, node.v.y, node.v.node, node.v.progress))
        self.assertFalse(node.v.charging)
        node.v.transport_connected()
        node.v.advance(10)
        self.assertTrue(node.v.recovery_required)
        self.assertEqual(position, (node.v.x, node.v.y, node.v.node, node.v.progress))


if __name__ == '__main__':
    unittest.main()
