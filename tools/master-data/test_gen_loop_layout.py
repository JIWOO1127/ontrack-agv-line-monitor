"""단방향 순환로 지도(T3-109) 생성기와 그 결과(docs/design/master-data-loop/) 시험.

실행: python -m unittest discover -s tools/master-data -v

교착이 생길 수 없다는 근거(docs/adr/0023-one-way-loop-traffic.md)를 데이터로 확인한다:
1) 차선 간선은 모두 단방향, 양방향은 막다른 도크·충전·대기 곁가지뿐
2) 교차로(갈림·합류·도크 입구) 노드에서는 서지 않으므로, 서로 기다리는 원은 정지 가능한 노드로만 이뤄진다
3) 실제 경로 위 가장 작은 원의 정지 가능한 노드 수 > 그 통로망 AGV 대수 → 원을 다 채울 수 없다
"""

from __future__ import annotations

import json
import unittest
from collections import defaultdict
from pathlib import Path
from unittest import mock

import gen_loop_layout as gen
import test_master_data as base

LOOP = gen.OUT
# 3D 화면의 AGV 길이(frontend/src/components/scene/agvMesh.js AGV_SIZE.L). 차선 위 정지 칸 간격의 하한
AGV_LENGTH = {gen.BODY: 4.4, gen.PARTS: 2.4}
STOP_KINDS = {"dock", "charge", "park"}


def rows(name: str) -> list[dict]:
    return json.loads((LOOP / f"{name}.json").read_text(encoding="utf-8"))["rows"]


class Graph:
    """한 통로망의 방향 그래프와 정지 금지(교차로) 판정. FMS 에 넣을 규칙과 같은 정의다."""

    def __init__(self, network: str):
        self.nodes = {n["node_id"]: n for n in rows("nodes") if n["network"] == network}
        self.edges = [e for e in rows("edges") if e["network"] == network]
        self.out, self.inn = defaultdict(set), defaultdict(set)
        self.one_way_touch = set()
        for e in self.edges:
            a, b = e["from_node"], e["to_node"]
            self.out[a].add(b)
            self.inn[b].add(a)
            if e["direction"] == gen.BOTH:
                self.out[b].add(a)
                self.inn[a].add(b)
            else:
                self.one_way_touch |= {a, b}

    def junction(self, n: str) -> bool:
        """단방향 간선이 닿는 노드 중 들어오는 길이나 나가는 길이 둘 이상이면 교차로(정지 금지)."""
        return n in self.one_way_touch and (len(self.inn[n]) > 1 or len(self.out[n]) > 1)

    def stoppable(self, n: str) -> bool:
        return not self.junction(n)


def wait_ring_girth(g: Graph, stations: list[str]) -> tuple[float, list[str]]:
    """모든 노드 → 모든 스테이션 경로에서 연속한 정지 가능 노드를 이어 만든 그래프의 가장 짧은 원."""
    succ = defaultdict(set)
    for a in g.nodes:
        for b in stations:
            if a == b:
                continue
            path, _ = gen.shortest(g.edges, a, b)
            if path is None:
                continue
            stops = [n for n in path if g.stoppable(n)]
            for u, v in zip(stops, stops[1:]):
                succ[u].add(v)
    best, ring = float("inf"), []
    for s in list(succ):
        dist, par, queue = {s: 0}, {s: None}, [s]
        for u in queue:
            for v in succ[u]:
                if v == s and dist[u] + 1 < best:
                    best, c = dist[u] + 1, [u]
                    while par[c[-1]] is not None:
                        c.append(par[c[-1]])
                    ring = c[::-1]
                if v not in dist:
                    dist[v], par[v] = dist[u] + 1, u
                    queue.append(v)
    return best, ring


class GeneratedFilesTest(unittest.TestCase):
    def test_saved_files_are_what_the_generator_makes(self):
        with mock.patch("builtins.print"):
            self.assertEqual(0, gen.main(["--check"]), "gen_loop_layout.py 를 다시 돌려 docs/design/master-data-loop/ 를 갱신하세요")

    def test_unchanged_sheets_are_copied_as_is(self):
        for path in sorted(gen.SRC.glob("*.json")):
            if path.stem in gen.CHANGED:
                continue
            with self.subTest(sheet=path.name):
                self.assertEqual(path.read_text(encoding="utf-8"), (LOOP / path.name).read_text(encoding="utf-8"))

    def test_building_twice_gives_the_same_result(self):
        self.assertEqual(gen.dumps(gen.build()), gen.dumps(gen.build()))

    def test_keep_parts_leaves_the_old_parts_network(self):
        old = {name: json.loads((gen.SRC / f"{name}.json").read_text(encoding="utf-8"))["rows"]
               for name in ("nodes", "edges")}
        sheets = gen.build(keep_parts=True)
        for name in ("nodes", "edges"):
            with self.subTest(sheet=name):
                self.assertEqual([r for r in old[name] if r["network"] == gen.PARTS],
                                 [r for r in sheets[name]["rows"] if r["network"] == gen.PARTS])
        self.assertTrue(all(e["direction"] == gen.ONE_WAY or e["network"] == gen.PARTS
                            or "D_" in e["from_node"] + e["to_node"] for e in sheets["edges"]["rows"]))


class LoopFileFormatTest(base.FileFormatTest):
    """기존 형식 시험을 새 폴더에 그대로 적용한다."""

    @classmethod
    def setUpClass(cls):
        cls._patch = mock.patch.object(base, "DATA", LOOP)
        cls._patch.start()
        super().setUpClass()

    @classmethod
    def tearDownClass(cls):
        cls._patch.stop()
        super().tearDownClass()


class LoopReferenceTest(base.ReferenceTest):
    """기존 참조 시험을 새 폴더에 그대로 적용한다."""

    @classmethod
    def setUpClass(cls):
        cls._patch = mock.patch.object(base, "DATA", LOOP)
        cls._patch.start()
        super().setUpClass()

    @classmethod
    def tearDownClass(cls):
        cls._patch.stop()
        super().tearDownClass()


class OneWayLoopTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.stations = rows("stations")
        cls.agvs = rows("agvs")
        cls.graphs = {net: Graph(net) for net in (gen.BODY, gen.PARTS)}

    def stations_of(self, net: str) -> list[str]:
        return [s["node_id"] for s in self.stations if s["agv_kind"] == net]

    def test_lanes_are_one_way_and_only_dead_end_spurs_are_two_way(self):
        for net, g in self.graphs.items():
            for e in g.edges:
                a, b = g.nodes[e["from_node"]], g.nodes[e["to_node"]]
                with self.subTest(net=net, edge=(a["node_id"], b["node_id"])):
                    self.assertIn(e["direction"], (gen.ONE_WAY, gen.BOTH))
                    if e["direction"] == gen.BOTH:
                        end = [n for n in (a, b) if n["kind"] in STOP_KINDS]
                        self.assertEqual(1, len(end), "양방향은 도크·충전·대기 곁가지 하나만")
                        self.assertEqual(1, len(g.out[end[0]["node_id"]]), "곁가지 끝은 막다른 곳이어야 한다")
                    if a["kind"] == "aisle" and b["kind"] == "aisle":
                        self.assertEqual(gen.ONE_WAY, e["direction"])

    def test_every_station_reaches_every_other_station_of_its_network(self):
        rm = {(r["from_station"], r["to_station"]) for r in rows("route_matrix")}
        for net in self.graphs:
            ids = [s["station_id"] for s in self.stations if s["agv_kind"] == net]
            for a in ids:
                for b in ids:
                    if a != b:
                        with self.subTest(net=net, pair=(a, b)):
                            self.assertIn((a, b), rm)

    def test_route_matrix_follows_edge_directions_and_lengths(self):
        length = {}
        for g in self.graphs.values():
            for e in g.edges:
                length[(e["from_node"], e["to_node"])] = e["length_m"]
                if e["direction"] == gen.BOTH:
                    length[(e["to_node"], e["from_node"])] = e["length_m"]
        for r in rows("route_matrix"):
            path = [p.strip() for p in r["node_path"].split("→")]
            with self.subTest(route=(r["from_station"], r["to_station"])):
                for a, b in zip(path, path[1:]):
                    self.assertIn((a, b), length, f"{a} → {b} 는 갈 수 없는 방향")
                self.assertAlmostEqual(r["length_m"], sum(length[p] for p in zip(path, path[1:])), delta=0.06)

    def test_routes_never_pass_through_another_stop_point(self):
        kinds = {n["node_id"]: n["kind"] for g in self.graphs.values() for n in g.nodes.values()}
        for r in rows("route_matrix"):
            middle = [p.strip() for p in r["node_path"].split("→")][1:-1]
            with self.subTest(route=(r["from_station"], r["to_station"])):
                self.assertFalse([n for n in middle if kinds[n] in STOP_KINDS])

    def test_smallest_wait_ring_is_longer_than_the_fleet(self):
        """교착 불가능 조건: 원을 다 채우려면 정지 가능 노드 수만큼 AGV 가 필요하다."""
        for net, g in self.graphs.items():
            fleet = sum(1 for a in self.agvs if a["agv_kind"] == net)
            girth, ring = wait_ring_girth(g, self.stations_of(net))
            with self.subTest(net=net, fleet=fleet, ring=ring):
                self.assertGreater(girth, fleet)

    def test_girth_check_catches_a_small_ring(self):
        """시험이 실제로 잡는지: 셀 사이(S2~S3)에 북쪽으로 올라가는 길을 하나 더 넣으면 원이 2칸이 된다."""
        g = self.graphs[gen.BODY]
        bad = Graph.__new__(Graph)
        bad.nodes, bad.out, bad.inn = dict(g.nodes), defaultdict(set), defaultdict(set)
        bad.one_way_touch = set(g.one_way_touch)
        extra = {"from_node": "VS0394", "to_node": "VN0394", "network": gen.BODY, "length_m": 4,
                 "direction": gen.ONE_WAY, "traffic_zone": None}
        bad.edges = g.edges + [extra]
        for e in bad.edges:
            bad.out[e["from_node"]].add(e["to_node"])
            bad.inn[e["to_node"]].add(e["from_node"])
            if e["direction"] == gen.BOTH:
                bad.out[e["to_node"]].add(e["from_node"])
                bad.inn[e["from_node"]].add(e["to_node"])
        girth, _ = wait_ring_girth(bad, self.stations_of(gen.BODY))
        self.assertLessEqual(girth, 4)

    def test_stop_points_on_lanes_leave_room_for_an_agv(self):
        """같은 차선 위(y 가 같은) 단방향 간선. 차선 사이 연결(세로)은 차선 간격이 AGV 폭보다 넓어 따로 보지 않는다."""
        for net, g in self.graphs.items():
            for e in g.edges:
                a, b = e["from_node"], e["to_node"]
                same_lane = g.nodes[a]["y"] == g.nodes[b]["y"]
                if e["direction"] != gen.ONE_WAY or not same_lane or (g.junction(a) and g.junction(b)):
                    continue
                with self.subTest(net=net, edge=(a, b)):
                    self.assertGreaterEqual(e["length_m"], AGV_LENGTH[net])

    def test_station_ids_and_kinds_are_kept(self):
        old = {s["station_id"]: s for s in json.loads((gen.SRC / "stations.json").read_text(encoding="utf-8"))["rows"]}
        nodes = {n["node_id"]: n for g in self.graphs.values() for n in g.nodes.values()}
        self.assertEqual(set(old), {s["station_id"] for s in self.stations})
        for s in self.stations:
            with self.subTest(station=s["station_id"]):
                n = nodes[s["node_id"]]
                self.assertEqual(s["station_id"], n["station_id"])
                self.assertEqual((s["x"], s["y"]), (n["x"], n["y"]))
                self.assertIn(n["kind"], STOP_KINDS)

    def test_kitting_entrance_is_intersection_int01(self):
        g = self.graphs[gen.PARTS]
        zoned = [(e["from_node"], e["to_node"]) for e in g.edges if e["traffic_zone"] == "INT-01"]
        self.assertIn(("PS_KT", "D_KT"), zoned)
        self.assertEqual(3, len(zoned))
        self.assertTrue(g.junction("PS_KT"))


if __name__ == "__main__":
    unittest.main()
