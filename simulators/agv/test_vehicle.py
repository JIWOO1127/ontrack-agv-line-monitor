import unittest

from agv.helpers import join, shortest_path
from agv.vehicle import AgvVehicle, Phase
from common import masterdata

M = masterdata.load()
SPEC = {a.agv_id: a for a in M.agvs}["AGV-B01"]


def length(path):
    return sum(M.edge_length[(a, b)] for a, b in zip(path, path[1:]))


def cargo_path():
    """D_WB(대기) → D_BF(픽업) → D_S2(하역). FMS 가 만드는 order 와 같은 모양."""
    return join(shortest_path(M, "D_WB", "D_BF"), shortest_path(M, "D_BF", "D_S2"))


def run(vehicle, seconds, step=0.1):
    t = 0.0
    while t < seconds - 1e-9:
        vehicle.advance(step)
        t += step


class VehicleTest(unittest.TestCase):
    def setUp(self):
        self.v = AgvVehicle(SPEC, M, dwell_sec=5.0)

    def test_starts_at_home_station_node(self):
        self.assertEqual("D_WB", self.v.node)
        self.assertEqual((122.5, 23.8), (self.v.x, self.v.y))
        self.assertEqual(Phase.IDLE, self.v.phase)

    def test_follows_the_node_path_and_takes_edge_length_over_speed(self):
        path = shortest_path(M, "D_WB", "D_BF")  # 21.6 m, 빈 차 1.2 m/s → 18 s
        self.assertAlmostEqual(21.6, length(path), places=6)
        self.assertTrue(self.v.accept_order("T-1", path))
        run(self.v, 17.0)
        self.assertNotEqual("D_BF", self.v.node)
        self.assertTrue(self.v.driving)
        run(self.v, 1.2)
        self.assertEqual("D_BF", self.v.node)

    def test_stops_at_pickup_node_then_carries_the_body_to_the_drop_node(self):
        first = shortest_path(M, "D_WB", "D_BF")
        pick_at = length(first) / 1.2
        self.assertTrue(self.v.accept_order("T-2", cargo_path()))
        run(self.v, pick_at + 0.5)
        self.assertEqual(("D_BF", False, Phase.DWELL), (self.v.node, self.v.driving, self.v.phase))
        self.assertEqual([], self.v.loads, "싣는 동안은 아직 비어 있다")
        run(self.v, 5.0)
        self.assertEqual(["T-2"], self.v.loads)
        self.assertTrue(self.v.driving)
        run(self.v, 120)
        self.assertEqual("D_S2", self.v.node)
        self.assertFalse(self.v.driving)
        self.assertEqual([], self.v.loads, "내린 뒤에는 비어 있다")
        self.assertEqual([], self.v.pending_nodes())
        self.assertEqual([], self.v.pending_edges())

    def test_order_id_is_kept_after_the_order_is_finished(self):
        self.v.accept_order("T-3", cargo_path())
        run(self.v, 200)
        self.assertEqual(Phase.DONE, self.v.phase)
        self.assertEqual("T-3", self.v.order_id)

    def test_loaded_speed_is_slower_than_empty_speed(self):
        first = shortest_path(M, "D_WB", "D_BF")
        second = shortest_path(M, "D_BF", "D_S2")
        expected = length(first) / 1.2 + 5 + length(second) / 1.0 + 5
        self.v.accept_order("T-4", cargo_path())
        t = 0.0
        while self.v.phase != Phase.DONE and t < 600:
            self.v.advance(0.1)
            t += 0.1
        self.assertAlmostEqual(expected, t, delta=0.3)

    def test_same_order_id_twice_is_executed_once(self):
        self.assertTrue(self.v.accept_order("T-5", cargo_path()))
        run(self.v, 3)
        node = self.v.node
        self.assertFalse(self.v.accept_order("T-5", cargo_path()))
        self.assertEqual([], self.v.errors, "중복은 오류가 아니다")
        self.assertEqual(node, self.v.node)

    def test_unknown_node_is_rejected_and_state_is_unchanged(self):
        self.assertFalse(self.v.accept_order("T-6", ["D_WB", "NOPE"]))
        self.assertEqual(Phase.IDLE, self.v.phase)
        self.assertEqual("", self.v.order_id)
        self.assertEqual("orderError", self.v.errors[0]["errorType"])

    def test_path_without_an_edge_is_rejected(self):
        self.assertFalse(self.v.accept_order("T-7", ["D_WB", "D_S2"]))
        self.assertIn("없는 간선", self.v.errors[0]["errorDescription"])

    def test_order_not_starting_at_the_current_node_is_rejected(self):
        self.assertFalse(self.v.accept_order("T-8", ["D_BF", "V_BF"]))
        self.assertIn("현재 위치", self.v.errors[0]["errorDescription"])

    def test_new_order_while_busy_is_rejected(self):
        self.v.accept_order("T-9", cargo_path())
        run(self.v, 2)
        self.assertFalse(self.v.accept_order("T-10", ["D_WB", "V_CB2"]))
        self.assertEqual("T-9", self.v.order_id)

    def test_zero_battery_refuses_an_order(self):
        self.v.battery = 0.0
        self.assertFalse(self.v.accept_order("T-11", shortest_path(M, "D_WB", "D_BF")))
        self.assertEqual("batteryError", self.v.errors[0]["errorType"])

    def test_error_clears_after_ttl(self):
        self.v.accept_order("T-12", ["D_WB", "NOPE"])
        run(self.v, 11)
        self.assertEqual([], self.v.errors)

    def test_battery_drops_per_meter_when_moving(self):
        self.v.accept_order("T-13", shortest_path(M, "D_WB", "D_BF"))  # 21.6 m, 18 s
        run(self.v, 30)
        self.assertAlmostEqual(100 - 0.012 * 21.6 - 0.0003 * (30 - 18), self.v.battery, delta=0.02)

    def test_battery_charges_at_a_charging_station_node(self):
        v = AgvVehicle(SPEC, M, battery=50.0)
        v.node = "D_CHB1"
        run(v, 10)
        self.assertTrue(v.charging)
        self.assertAlmostEqual(51.0, v.battery, delta=0.05)

    def test_battery_does_not_charge_at_the_waiting_position(self):
        run(self.v, 10)
        self.assertFalse(self.v.charging)
        self.assertLess(self.v.battery, 100.0)

    def test_paused_agv_does_not_move(self):
        self.v.accept_order("T-14", cargo_path())
        self.v.paused = True
        run(self.v, 10)
        self.assertEqual("D_WB", self.v.node)
        self.assertFalse(self.v.driving)

    def test_starting_at_a_load_node_loads_before_leaving(self):
        v = AgvVehicle(SPEC, M, dwell_sec=3.0)
        v.node = "D_S2"
        v.x, v.y = M.nodes["D_S2"].x, M.nodes["D_S2"].y
        self.assertTrue(v.accept_order("T-15", shortest_path(M, "D_S2", "D_Q1")))
        self.assertEqual(Phase.DWELL, v.phase)
        self.assertFalse(v.driving)
        run(v, 3.1)
        self.assertTrue(v.driving)
        self.assertEqual(["T-15"], v.loads)

    def test_cancel_at_next_node_keeps_order_identity(self):
        self.v.accept_order("T-16", cargo_path())
        run(self.v, 3)
        self.v.cancel()
        self.assertTrue(self.v.cancel_pending)
        run(self.v, 100)
        self.assertEqual("T-16", self.v.order_id)
        self.assertEqual(Phase.IDLE, self.v.phase)


if __name__ == "__main__":
    unittest.main()
