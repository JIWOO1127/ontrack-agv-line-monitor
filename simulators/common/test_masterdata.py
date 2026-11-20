import unittest

from common import masterdata


class MasterDataTest(unittest.TestCase):
    def test_loads_real_master_data(self):
        m = masterdata.load()
        self.assertEqual(6, len(m.agvs))
        self.assertEqual(46, len(m.nodes))
        self.assertEqual("D_WB", m.stations["ST-WAIT-B1"].node_id)
        homes = [a.home_station for a in m.agvs]
        self.assertEqual(len(homes), len(set(homes)), "AGV마다 대기 스테이션이 달라야 함")
        self.assertEqual(0.012, m.setting("이동 소모율"))

    def test_edges_are_usable_in_both_directions(self):
        m = masterdata.load()
        path = ["D_WB", "V_CB2", "V_CB1", "V_BF", "D_BF"]  # docs/plan/T3-18.md §5, 21.6 m
        total = sum(m.edge_length[(a, b)] for a, b in zip(path, path[1:]))
        self.assertAlmostEqual(21.6, total, places=6)
        total_back = sum(m.edge_length[(b, a)] for a, b in zip(path, path[1:]))
        self.assertAlmostEqual(21.6, total_back, places=6)


if __name__ == "__main__":
    unittest.main()
