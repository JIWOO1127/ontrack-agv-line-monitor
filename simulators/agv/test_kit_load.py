import json
import unittest
from agv.helpers import shortest_path, join, vda_order
from agv.node import AgvNode
from agv.vehicle import AgvVehicle
from agv.test_node import M
from agv.test_extended_orders import handling, state, send
from agv.test_instant_actions import action


class KitLoadTest(unittest.TestCase):
    def robot(self):
        spec = next(a for a in M.agvs if a.agv_id == 'AGV-P01')
        return AgvNode(AgvVehicle(spec, M, dwell_sec=1, handling_mode='explicit'))

    def order(self, n):
        path = join(shortest_path(M, n.v.node, 'D_KT'), shortest_path(M, 'D_KT', 'D_S2S'))
        d = vda_order(n.agv_id, 'KIT-JOB', path)
        for kind, node, aid in [('pick', 'D_KT', 'kit-pick'), ('drop', 'D_S2S', 'kit-drop')]:
            a = handling(kind, aid, 'KIT-LOAD-1')
            a['actionParameters'][1]['value'] = 'KIT'
            d['nodes'][path.index(node)]['actions'] = [a]
        return d

    def test_pick_drop_reports_kit_and_no_duplicate_pick(self):
        n = self.robot()
        d = self.order(n)
        send(n, d)
        messages = [json.loads(m[1]) for m in n.tick(1000)]
        self.assertTrue(any(s['loads'] == [{'loadId':'KIT-LOAD-1','loadType':'KIT'}] for s in messages))
        self.assertEqual([], state(n)['loads'])
        send(n, d)
        self.assertEqual([], state(n)['loads'])

    def test_loaded_cancel_preserves_kit_type(self):
        n = self.robot()
        send(n, self.order(n))
        for _ in range(3000):
            n.tick(.1)
            if n.v.loads: break
        action(n, 'cancelOrder', 'cancel-kit')
        n.tick(1000)
        self.assertEqual([{'loadId':'KIT-LOAD-1','loadType':'KIT'}], state(n)['loads'])

    def test_legacy_parts_order_also_reports_kit_for_current_fms(self):
        n = self.robot()
        n.v.handling_mode = 'auto'
        data = self.order(n)
        for node in data['nodes']: node['actions'] = []
        send(n, data)
        for _ in range(3000):
            n.tick(.1)
            if n.v.loads: break
        self.assertTrue(n.v.loads)
        self.assertEqual('KIT', state(n)['loads'][0]['loadType'])

    def test_wrong_drop_type_fails_and_preserves_kit(self):
        n = self.robot()
        data = self.order(n)
        data['nodes'][-1]['actions'][0]['actionParameters'][1]['value'] = 'BODY'
        send(n, data)
        n.tick(1000)
        s = state(n)
        self.assertEqual([{'loadId':'KIT-LOAD-1','loadType':'KIT'}], s['loads'])
        self.assertEqual('FAILED', next(a for a in s['actionStates'] if a['actionId']=='kit-drop')['actionStatus'])


if __name__ == '__main__':
    unittest.main()
