import unittest

from production.events import EquipStatus
from production.factory import Factory
from production.test_faults import M, START, cell_with_body


class ObservationSnapshotTest(unittest.TestCase):
    def test_initial_entities_and_inventory_come_from_master_data(self):
        f = Factory(M, START)
        s = f.observation_snapshot()
        expected = sorted(e for items in M.equipment_by_zone.values() for e, _ in items
                          if e not in {"S1-PLC1", "Q-CV1"})
        self.assertEqual(expected, [e["equip_id"] for e in s["equipments"]])
        self.assertEqual({(r["cell_id"], r["kit_code"]): r["stock"] for r in s["inventories"]}, M.initial_stock)
        self.assertEqual(["BF", "IN", "M1", "M2", "M3", "M4", "M5"], [r["zone_id"] for r in s["lines"]])

    def test_read_does_not_consume_events_or_mutate_factory(self):
        f = cell_with_body()
        f.inject_fault("S2-EQ1", "JAM")
        queued = list(f.events)
        a = f.observation_snapshot()
        self.assertEqual(queued, f.events)
        self.assertEqual(a, f.observation_snapshot())
        a["equipments"][0]["state"] = "MUTATED"
        a["inventories"][0]["stock"] = -999
        self.assertNotEqual(a, f.observation_snapshot())
        self.assertEqual(queued, f.drain())

    def test_snapshot_matches_current_per_equipment_state(self):
        f = cell_with_body()
        f.inject_fault("S2-EQ1", "JAM")
        f.drain()
        s = f.observation_snapshot()
        eq = {e["equip_id"]: e for e in s["equipments"]}
        self.assertEqual("FAULT", eq["S2-EQ1"]["state"])
        self.assertEqual("STOP", eq["S2-EQ2"]["state"])
        self.assertEqual("PV5-261116-0001", eq["S2-EQ2"]["current_body_no"])
        self.assertEqual(f.now, s["sim_time_s"])
        self.assertEqual(0, s["out_count"])
        expected = {e.equip_id: e.state for e in f.status_snapshot() if isinstance(e, EquipStatus)}
        self.assertEqual(expected, {key: row["state"] for key, row in eq.items()})

    def test_current_inventory_and_bf_occupancy_are_observed(self):
        f = Factory(M, START)
        f.supply_kit("S4", "KIT-S1", 3)
        s = f.observation_snapshot()
        inventory = {(e["cell_id"], e["kit_code"]): e["stock"] for e in s["inventories"]}
        self.assertEqual(f.stock[("S4", "KIT-S1")], inventory[("S4", "KIT-S1")])
        bf = next(r for r in s["lines"] if r["zone_id"] == "BF")
        self.assertEqual(0, bf["occupied"])
        self.assertEqual(f.bf_capacity, bf["capacity"])
