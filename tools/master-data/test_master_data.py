"""기준정보 JSON(docs/design/master-data/)의 형식과 참조 무결성 시험.

실행: python -m unittest discover -s tools/master-data -v

KNOWN_GAPS는 시트에서 아직 정리하지 않은 칸이다(범위 표기 "Q1~Q3", 설명 문장 등).
시트를 고치면 여기서도 지운다. 목록에 없는 새 빈틈이 생기면 시험이 실패한다.
"""

from __future__ import annotations

import datetime as dt
import json
import tempfile
import unittest
from unittest import mock
from pathlib import Path

import xlsx2json

DATA = Path(__file__).resolve().parents[2] / "docs" / "design" / "master-data"

KNOWN_GAPS = {
    # 설비 → 구역: 한 설비가 여러 구역에 걸침
    "equipment.zone_id": {"Q-CV1:Q1~Q3"},
    # 태그 → 설비: 여러 설비를 한 줄로 묶어 적음
    "tags.equip_id": {
        "S2~S4-EQ1/EQ2",
        "S1~S4 (도킹 자리)",
        "메인 라인 (M1~M5)",
        "BF, S1~S4, Q1~Q3, M1~M5",
        "IN",
        "S1~S4 설비 ②",
        "Q1~Q3",
    },
    # 운반 구간 → 스테이션: 충전 이동은 출발지가 AGV 현재 위치
    "routes.station": {"R-C01", "R-C02"},
    # 라우팅 → 구역: 셀 단계는 사양마다 다름
    "routing.zone_id": {"사양 시트의 셀 (S1~S4)"},
    # 사양 → 셀: 섀시는 셀을 거치지 않음
    "specs.cell": {"CHASSIS"},
}


def rows(name: str) -> list[dict]:
    return json.loads((DATA / f"{name}.json").read_text(encoding="utf-8"))["rows"]


def index(name: str, key: str) -> dict[str, dict]:
    return {r[key]: r for r in rows(name)}


class FileFormatTest(unittest.TestCase):
    def test_every_sheet_has_a_json_file_with_columns_and_rows(self):
        for file in filter(None, xlsx2json.SHEETS.values()):
            with self.subTest(file=file):
                body = json.loads((DATA / f"{file}.json").read_text(encoding="utf-8"))
                self.assertEqual({"sheet", "columns", "rows"}, set(body))
                self.assertTrue(body["rows"], "행이 없다")
                for row in body["rows"]:
                    self.assertEqual(body["columns"], list(row))

    def test_ids_are_unique(self):
        for file, key in [
            ("zones", "zone_id"), ("stations", "station_id"), ("nodes", "node_id"),
            ("equipment", "equip_id"), ("agvs", "agv_id"), ("routes", "route_id"),
            ("specs", "spec_code"), ("kits", "kit_code"),
        ]:
            with self.subTest(file=file):
                ids = [r[key] for r in rows(file)]
                self.assertTrue(all(ids), "빈 ID가 있다")
                self.assertEqual(len(ids), len(set(ids)), "ID가 겹친다")

    def test_codes_are_unique_within_group(self):
        pairs = [(r["code_group"], r["code"]) for r in rows("codes")]
        self.assertEqual(len(pairs), len(set(pairs)))

    def test_routing_seq_is_1_to_n(self):
        self.assertEqual(list(range(1, len(rows("routing")) + 1)), [r["seq"] for r in rows("routing")])

    def test_no_commercial_product_names(self):
        for path in DATA.glob("*.json"):
            text = path.read_text(encoding="utf-8")
            for original, _ in xlsx2json.PUBLIC_NAMES:
                with self.subTest(file=path.name, name=original):
                    self.assertNotIn(original, text)


class ReferenceTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.zones = index("zones", "zone_id")
        cls.stations = index("stations", "station_id")
        cls.nodes = index("nodes", "node_id")
        cls.equipment = index("equipment", "equip_id")
        cls.specs = index("specs", "spec_code")
        cls.kits = index("kits", "kit_code")

    def assertKnown(self, gap: str, missing: set):
        self.assertEqual(KNOWN_GAPS.get(gap, set()), missing, f"{gap}: 목록에 없는 빈틈이 생겼거나 고쳐졌다")

    def test_station_points_to_zone_node_and_equipment(self):
        for sid, s in self.stations.items():
            with self.subTest(station=sid):
                self.assertIn(s["zone_id"], self.zones)
                self.assertIn(s["node_id"], self.nodes)
                if s["equip_id"]:
                    self.assertIn(s["equip_id"], self.equipment)

    def test_station_and_node_point_to_each_other(self):
        for nid, n in self.nodes.items():
            if n["station_id"]:
                with self.subTest(node=nid):
                    self.assertEqual(nid, self.stations[n["station_id"]]["node_id"])
        linked = {n["station_id"] for n in self.nodes.values() if n["station_id"]}
        self.assertEqual(set(self.stations), linked, "노드가 가리키지 않는 스테이션")

    def test_edges_connect_nodes_of_the_same_network(self):
        for e in rows("edges"):
            with self.subTest(edge=(e["from_node"], e["to_node"])):
                self.assertIn(e["from_node"], self.nodes)
                self.assertIn(e["to_node"], self.nodes)
                self.assertEqual(e["network"], self.nodes[e["from_node"]]["network"])
                self.assertEqual(e["network"], self.nodes[e["to_node"]]["network"])
                self.assertGreater(e["length_m"], 0)

    def test_route_matrix_paths_follow_edges(self):
        edges = {frozenset((e["from_node"], e["to_node"])) for e in rows("edges")}
        for r in rows("route_matrix"):
            with self.subTest(route=(r["from_station"], r["to_station"])):
                path = [p.strip() for p in r["node_path"].split("→")]
                self.assertEqual(self.stations[r["from_station"]]["node_id"], path[0])
                self.assertEqual(self.stations[r["to_station"]]["node_id"], path[-1])
                for a, b in zip(path, path[1:]):
                    self.assertIn(frozenset((a, b)), edges, f"{a} - {b} 간선 없음")

    def test_equipment_zone(self):
        missing = {f"{k}:{e['zone_id']}" for k, e in self.equipment.items() if e["zone_id"] not in self.zones}
        self.assertKnown("equipment.zone_id", missing)

    def test_tag_equipment(self):
        missing = {t["equip_id"] for t in rows("tags") if t["equip_id"] not in self.equipment}
        self.assertKnown("tags.equip_id", missing)

    def test_agv_home_station_and_charge_zone(self):
        for a in rows("agvs"):
            with self.subTest(agv=a["agv_id"]):
                self.assertIn(a["home_station"], self.stations)
                self.assertIn(a["charge_zone"], self.zones)
                self.assertLess(a["battery_low_pct"], a["battery_full_pct"])

    def test_routes_stations(self):
        missing = {r["route_id"] for r in rows("routes")
                   if r["from_station"] not in self.stations or r["to_station"] not in self.stations}
        self.assertKnown("routes.station", missing)

    def test_routing_zone(self):
        missing = {r["zone_id"] for r in rows("routing") if r["zone_id"] not in self.zones}
        self.assertKnown("routing.zone_id", missing)

    def test_spec_cells(self):
        missing = {k for k, s in self.specs.items()
                   if s["default_cell"] not in self.zones or s["overflow_cell"] not in self.zones}
        self.assertKnown("specs.cell", missing)

    def test_spec_ratios_add_up_to_1(self):
        self.assertAlmostEqual(1.0, sum(s["ratio"] for s in self.specs.values()), places=6)

    def test_kits_inventory_and_plan_codes(self):
        for k in rows("kits"):
            self.assertIn(k["spec_code"], self.specs)
        for i in rows("inventory_policy"):
            with self.subTest(zone=i["zone_id"], kit=i["kit_code"]):
                self.assertIn(i["zone_id"], self.zones)
                self.assertIn(i["kit_code"], self.kits)
                self.assertLessEqual(i["reorder_point"], i["init_stock"])
                self.assertLessEqual(i["init_stock"], i["max_stock"])
        for p in rows("production_plan"):
            self.assertIn(p["spec"], self.specs)
            self.assertGreater(p["qty"], 0)


class ConverterTest(unittest.TestCase):
    def test_clean_values(self):
        self.assertEqual(3, xlsx2json.clean(3.0))
        self.assertEqual(2.5, xlsx2json.clean(2.5))
        self.assertEqual("09:00:00", xlsx2json.clean(dt.time(9, 0)))
        self.assertIsNone(xlsx2json.clean("   "))
        self.assertEqual("작업자 HMI 쓰기", xlsx2json.clean(" SMWP 쓰기 "))

    def test_converting_twice_gives_the_same_files(self):
        try:
            from openpyxl import Workbook
        except ImportError:
            self.skipTest("openpyxl 없음")
        with tempfile.TemporaryDirectory() as tmp:
            tmp = Path(tmp)
            wb = Workbook()
            wb.remove(wb.active)
            for name in xlsx2json.SHEETS:
                ws = wb.create_sheet(name)
                ws.append(["id", "value"])
                ws.append(["A", 1.0])
                ws.append([None, None])  # 빈 줄은 건너뜀
            xlsx = tmp / "in.xlsx"
            wb.save(xlsx)
            out = tmp / "out"
            self.assertEqual(0, xlsx2json.main([str(xlsx), "--out", str(out)]))
            first = {p.name: p.read_text(encoding="utf-8") for p in out.glob("*.json")}
            self.assertEqual(0, xlsx2json.main([str(xlsx), "--out", str(out), "--check"]))
            self.assertEqual(first, {p.name: p.read_text(encoding="utf-8") for p in out.glob("*.json")})
            body = json.loads(first["zones.json"])
            self.assertEqual([{"id": "A", "value": 1}], body["rows"])

    def test_workbook_is_closed_even_when_conversion_stops(self):
        # Windows는 열린 파일을 지울 수 없다. 변환이 끝나거나 멈춰도 파일을 닫아야 한다.
        try:
            import openpyxl
            from openpyxl import Workbook
        except ImportError:
            self.skipTest("openpyxl 없음")
        with tempfile.TemporaryDirectory() as tmp:
            wb = Workbook()
            wb.active.title = "새 시트"
            xlsx = Path(tmp) / "in.xlsx"
            wb.save(xlsx)
            real = openpyxl.load_workbook
            opened = []

            def spy(*args, **kwargs):
                book = real(*args, **kwargs)
                opened.append(mock.patch.object(book, "close", wraps=book.close).start())
                return book

            with mock.patch("openpyxl.load_workbook", side_effect=spy):
                with self.assertRaises(SystemExit):
                    xlsx2json.convert(xlsx)
            mock.patch.stopall()
            self.assertEqual(1, len(opened))
            opened[0].assert_called_once()

    def test_unknown_sheet_stops(self):
        try:
            from openpyxl import Workbook
        except ImportError:
            self.skipTest("openpyxl 없음")
        with tempfile.TemporaryDirectory() as tmp:
            wb = Workbook()
            wb.active.title = "새 시트"
            xlsx = Path(tmp) / "in.xlsx"
            wb.save(xlsx)
            with self.assertRaises(SystemExit):
                xlsx2json.convert(xlsx)


if __name__ == "__main__":
    unittest.main()
