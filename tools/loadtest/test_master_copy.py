"""기준정보 사본 생성 단위 테스트. 실행: python -m unittest discover -s tools/loadtest -v"""

from __future__ import annotations

import hashlib
import json
import tempfile
import unittest
from pathlib import Path

from loadgen import REAL_EQUIP_IDS, LINE_ZONES, is_replica, line_proxy_id, replica_id
from master_copy import LOAD_ZONE, make_copy

MASTER = Path(__file__).resolve().parents[2] / "docs" / "design" / "master-data-loop"


def tree_hash(folder: Path) -> str:
    h = hashlib.sha256()
    for f in sorted(folder.glob("*")):
        h.update(f.name.encode())
        h.update(f.read_bytes())
    return h.hexdigest()


def rows(folder: Path, sheet: str) -> list[dict]:
    return json.loads((folder / f"{sheet}.json").read_text(encoding="utf-8"))["rows"]


class MakeCopyTest(unittest.TestCase):

    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.out = Path(self.tmp.name) / "md-x3"

    def tearDown(self):
        self.tmp.cleanup()

    def test_original_folder_is_not_changed(self):
        before = tree_hash(MASTER)
        make_copy(MASTER, self.out, 3)
        self.assertEqual(before, tree_hash(MASTER))

    def test_rows_added_for_n_minus_1_units(self):
        make_copy(MASTER, self.out, 3)
        orig_eq, orig_agv, orig_zone = (len(rows(MASTER, s)) for s in ("equipment", "agvs", "zones"))
        self.assertEqual(orig_eq + 2 * (21 + 7), len(rows(self.out, "equipment")))
        self.assertEqual(orig_agv + 2 * 6, len(rows(self.out, "agvs")))
        self.assertEqual(orig_zone + 1, len(rows(self.out, "zones")))

    def test_other_sheets_are_copied_as_is(self):
        make_copy(MASTER, self.out, 3)
        for f in MASTER.glob("*.json"):
            if f.stem not in ("equipment", "agvs", "zones"):
                self.assertEqual(f.read_bytes(), (self.out / f.name).read_bytes(), f.name)

    def test_original_rows_are_unchanged_and_first(self):
        make_copy(MASTER, self.out, 3)
        for sheet in ("equipment", "agvs", "zones"):
            orig = rows(MASTER, sheet)
            self.assertEqual(orig, rows(self.out, sheet)[:len(orig)], sheet)

    def test_replica_equipment_ids_zone_and_type(self):
        make_copy(MASTER, self.out, 3)
        by_id = {r["equip_id"]: r for r in rows(self.out, "equipment")}
        orig = {r["equip_id"]: r for r in rows(MASTER, "equipment")}
        for unit in (2, 3):
            for eq in REAL_EQUIP_IDS:
                r = by_id[replica_id(eq, unit)]
                self.assertEqual(LOAD_ZONE, r["zone_id"])  # 셀 설비 목록(cellEquipments)에 안 낀다
                self.assertEqual(orig[eq]["equip_type"], r["equip_type"])  # 충전기 복제도 감시 제외(원본과 같은 조건)
            for zone in LINE_ZONES:
                r = by_id[line_proxy_id(zone, unit)]
                self.assertEqual(LOAD_ZONE, r["zone_id"])
                self.assertNotEqual("충전기", r["equip_type"])
        self.assertFalse(any(k.endswith("S1-PLC1") or k.endswith("Q-CV1") for k in by_id if is_replica(k)))

    def test_replica_agvs_are_not_body_agvs(self):
        make_copy(MASTER, self.out, 3)
        replicas = [r for r in rows(self.out, "agvs") if is_replica(r["agv_id"])]
        self.assertEqual(12, len(replicas))
        stations = {r["station_id"] for r in rows(self.out, "stations")}
        zones = {r["zone_id"] for r in rows(self.out, "zones")}
        for r in replicas:
            self.assertEqual("부품", r["agv_kind"])  # 정지 권고는 차체 AGV만 본다
            self.assertIn(r["home_station"], stations)
            self.assertIn(r["charge_zone"], zones)

    def test_load_zone_is_not_cell_and_not_in_routing(self):
        make_copy(MASTER, self.out, 3)
        zone = next(r for r in rows(self.out, "zones") if r["zone_id"] == LOAD_ZONE)
        self.assertNotEqual("셀", zone["zone_type"])
        self.assertNotIn(LOAD_ZONE, {r["zone_id"] for r in rows(self.out, "routing")})
        self.assertNotIn(LOAD_ZONE, {r["zone_id"] for r in rows(MASTER, "zones")})

    def test_all_keys_unique(self):
        make_copy(MASTER, self.out, 5)
        for sheet, key in (("equipment", "equip_id"), ("agvs", "agv_id"), ("zones", "zone_id")):
            ids = [r[key] for r in rows(self.out, sheet)]
            self.assertEqual(len(ids), len(set(ids)), sheet)

    def test_same_input_twice_gives_same_files(self):
        a = Path(self.tmp.name) / "a"
        b = Path(self.tmp.name) / "b"
        make_copy(MASTER, a, 4)
        make_copy(MASTER, b, 4)
        self.assertEqual(tree_hash(a), tree_hash(b))

    def test_scale_1_is_a_plain_copy_plus_zone(self):
        make_copy(MASTER, self.out, 1)
        self.assertEqual(len(rows(MASTER, "equipment")), len(rows(self.out, "equipment")))

    def test_existing_output_folder_is_refused(self):
        self.out.mkdir()
        with self.assertRaises(FileExistsError):
            make_copy(MASTER, self.out, 2)

    def test_output_inside_source_is_refused(self):
        with self.assertRaises(ValueError):
            make_copy(MASTER, MASTER / "x2", 2)

    def test_bad_scale_is_refused(self):
        with self.assertRaises(ValueError):
            make_copy(MASTER, self.out, 0)


if __name__ == "__main__":
    unittest.main()
