import argparse
import unittest
from datetime import datetime, timezone

from common import masterdata
from production import options
from production.events import EquipEvent
from production.factory import Factory

M = masterdata.load()
START = datetime(2026, 11, 16, 1, 0, 0, tzinfo=timezone.utc)


class OptionsTest(unittest.TestCase):
    def test_parsers(self):
        self.assertEqual(("S2-EQ1", 120.0, 300.0), options.parse_fault("S2-EQ1@120+300"))
        self.assertEqual(("S2-EQ1", 120.0, 0.0), options.parse_fault("S2-EQ1@120"))
        self.assertEqual(("S2", "KIT-S2", 600.0, 5), options.parse_supply("S2:KIT-S2@600+5"))
        self.assertEqual(("S2", "KIT-S2", 0), options.parse_stock("S2:KIT-S2=0"))

    def test_bad_values_are_rejected_with_a_clear_message(self):
        for fn, text in [(options.parse_fault, "S2-EQ1"), (options.parse_fault, "@120"), (options.parse_fault, "S2-EQ1@x+1"),
                         (options.parse_supply, "S2@600+5"), (options.parse_supply, "S2:KIT-S2@600"),
                         (options.parse_stock, "S2:KIT-S2"), (options.parse_stock, "S2:KIT-S2=x")]:
            with self.assertRaises(argparse.ArgumentTypeError, msg=text):
                fn(text)

    def test_argparse_wiring(self):
        p = argparse.ArgumentParser()
        options.add_arguments(p)
        a = p.parse_args(["--fault", "S2-EQ1@10+20", "--fault", "M1-EQ1@5", "--supply", "S2:KIT-S2@50+3",
                          "--stock", "S2:KIT-S2=0", "--enforce-stock"])
        self.assertEqual(2, len(a.fault))
        self.assertTrue(a.enforce_stock)

    def test_schedule_injects_fault_and_recovery_at_the_given_times(self):
        f = Factory(M, START)
        options.schedule(f, faults=[("S2-EQ1", 10.0, 30.0)])
        out = []
        for _ in range(60):
            f.tick(1)
            out += f.drain()
        events = [(round(e.t), e.event_type) for e in out if isinstance(e, EquipEvent)]
        self.assertEqual([(10, "FAULT"), (40, "RECOVER")], events)

    def test_fault_without_duration_stays_faulted(self):
        f = Factory(M, START)
        options.schedule(f, faults=[("S2-EQ1", 5.0, 0.0)])
        for _ in range(100):
            f.tick(1)
        self.assertIn("S2-EQ1", f.faults)

    def test_schedule_sets_stock_and_supplies(self):
        f = Factory(M, START)
        options.schedule(f, supplies=[("S2", "KIT-S2", 10.0, 4)], stocks=[("S2", "KIT-S2", 1)])
        self.assertEqual(1, f.stock[("S2", "KIT-S2")])
        for _ in range(12):
            f.tick(1)
        self.assertEqual(5, f.stock[("S2", "KIT-S2")])

    def test_unknown_equipment_or_zone_fails_at_startup(self):
        f = Factory(M, START)
        with self.assertRaises(ValueError):
            options.schedule(f, faults=[("NOPE", 1.0, 1.0)])
        with self.assertRaises(ValueError):
            options.schedule(f, supplies=[("S9", "KIT-S2", 1.0, 1)])
        with self.assertRaises(ValueError):
            options.schedule(f, stocks=[("S9", "KIT-S2", 1)])


if __name__ == "__main__":
    unittest.main()
