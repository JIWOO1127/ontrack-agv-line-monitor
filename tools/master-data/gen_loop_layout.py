"""단방향 순환로 지도(T3-109) 생성기.

지금 기준정보(docs/design/master-data/)를 읽어 차체·부품 통로망만 단방향 순환로로 바꾼 기준정보 한 벌을
docs/design/master-data-loop/ 에 쓴다. 다른 시트는 그대로 복사한다. 옛 지도는 건드리지 않는다
(시연 중 문제가 생기면 각 프로그램의 기준정보 폴더만 옛 폴더로 바꾸면 된다).

    python tools/master-data/gen_loop_layout.py            # 쓰기
    python tools/master-data/gen_loop_layout.py --check    # 다시 만든 결과가 저장된 파일과 같은지 확인만
    python tools/master-data/gen_loop_layout.py --keep-parts   # 부품 통로망만 옛 배치로 되돌릴 때

배치 규칙(docs/adr/0023-one-way-loop-traffic.md):
- 차체: 북쪽 차선(y=16)은 서쪽으로만, 남쪽 차선(y=20)은 동쪽으로만. 셀 도크 S1~S4는 북쪽 차선에서 남쪽 차선을
  건너 바로 들어간다. BF·Q1은 지나가는 측선(대기 1칸). 대기 자리는 BF 앞 북쪽, 충전소는 동쪽 끝 남쪽.
  북쪽으로 올라가는 길은 BF 앞(x=124) 한 곳과 동쪽 끝뿐이다.
- 부품: 북쪽 차선(y=39.4)은 동쪽으로만, 남쪽 차선(y=42.4)은 서쪽으로만. 셀 키트 도크는 북쪽 차선에 붙고,
  S1S·S2S는 남쪽 차선에서 건너 들어갈 수도 있다. 키팅대·창고·충전소·대기 자리는 남쪽 차선에 붙는다.
  키팅대 입구는 교차로 INT-01 이다.
- 같은 차선 위 노드 간격은 AGV 길이보다 길게(차체 4.5 m ≥ 4.4 m, 부품 3.0 m ≥ 2.4 m) 둔다.
  다만 도크 입구가 몰린 곳(대기 자리·충전소)은 정지 금지 교차로라 더 가깝다.

경로 탐색은 FMS RouteFinder 와 같은 규칙(방향 그래프 다익스트라, 같은 길이면 직전 노드 ID 가 작은 쪽)이다.
"""

from __future__ import annotations

import argparse
import heapq
import json
import math
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SRC = ROOT / "docs" / "design" / "master-data"
OUT = ROOT / "docs" / "design" / "master-data-loop"
CHANGED = ("nodes", "edges", "stations", "zones", "route_matrix", "routes")
ONE_WAY, BOTH = "단방향", "양방향"
BODY, PARTS = "차체", "부품"


class Net:
    """한 통로망의 노드·간선(생성 중)."""

    def __init__(self, network: str):
        self.network = network
        self.nodes: dict[str, dict] = {}
        self.edges: list[dict] = []

    def node(self, node_id: str, x: float, y: float, kind: str = "aisle", label=None, station_id=None) -> str:
        if node_id in self.nodes:
            raise ValueError(f"같은 노드 ID: {node_id}")
        self.nodes[node_id] = {"node_id": node_id, "x": _num(x), "y": _num(y), "kind": kind,
                               "network": self.network, "label": label, "station_id": station_id}
        return node_id

    def edge(self, a: str, b: str, both: bool = False, zone=None):
        pa, pb = self.nodes[a], self.nodes[b]
        length = round(math.dist((pa["x"], pa["y"]), (pb["x"], pb["y"])), 2)
        self.edges.append({"from_node": a, "to_node": b, "network": self.network, "length_m": _num(length),
                           "direction": BOTH if both else ONE_WAY, "traffic_zone": zone})


def _num(v: float):
    v = round(float(v), 2)
    return int(v) if v == int(v) else v


def _half_up(v: float) -> int:
    return int(math.floor(v + 0.5))


def _fill(fixed: list[float], spacing: float) -> list[float]:
    """고정 지점 사이에 간격이 spacing 이상인 채움 노드를 넣는다(고르게)."""
    pts = sorted(set(round(x, 2) for x in fixed))
    out = set(pts)
    for a, b in zip(pts, pts[1:]):
        n = int((b - a) // spacing)
        for i in range(1, n):
            out.add(round(a + (b - a) * i / n, 2))
    return sorted(out)


def _lane(net: Net, prefix: str, y: float, xs: list[float], named: dict[float, tuple], eastbound: bool,
          zone_links: dict | None = None) -> dict[float, str]:
    ids = {}
    for x in xs:
        nid, label = named.get(x, (f"{prefix}{int(round(x * 10)):04d}", None))
        ids[x] = net.node(nid, x, y, label=label)
    order = sorted(xs) if eastbound else sorted(xs, reverse=True)
    for a, b in zip(order, order[1:]):
        net.edge(ids[a], ids[b], zone=(zone_links or {}).get((a, b)))
    return ids


# ------------------------------------------------------------------ 차체 통로망

def body_net() -> tuple[Net, dict[str, tuple]]:
    """차체 통로망과 옮긴 스테이션 좌표(station_id → (x, y))."""
    net = Net(BODY)
    yn, ys, yds, ydn = 16.0, 20.0, 23.8, 12.2
    cells = {"S1": 11.1, "S2": 30.0, "S3": 48.9, "S4": 67.9}
    q1 = dict(div=81.4, w=85.4, d=90.4, e=95.4, mrg=99.4)
    bf = dict(div=121.5, w=117.5, d=112.5, e=107.5, mrg=103.5)
    up, east = 124.0, 141.0
    homes = {"D_WB": 127.0, "D_WB2": 130.0, "D_WB3": 133.0, "D_WB4": 136.0}
    chargers = {"D_CHB1": 128.0, "D_CHB2": 131.0}

    s_named = {x: (f"V_{c}", f"{c} 셀 진입 교차로") for c, x in cells.items()}
    s_named.update({q1["div"]: ("V_Q1D", "Q1 측선 갈림"), q1["mrg"]: ("V_Q1M", "Q1 측선 합류"),
                    up: ("V_UP", "북쪽으로 올라가는 길"), chargers["D_CHB1"]: ("V_CB1", None),
                    chargers["D_CHB2"]: ("V_CB2", None), east: ("V_EAST", "동쪽 끝 회전")})
    n_named = {x: (f"VN_{c}", None) for c, x in cells.items()}
    n_named[cells["S1"]] = ("VN_S1", "서쪽 끝 회전")
    n_named.update({q1["div"]: ("VN_Q1", None), bf["mrg"]: ("VN_BFM", "BF 측선 합류"),
                    bf["div"]: ("VN_BFD", "BF 측선 갈림"), up: ("VN_UP", None), east: ("VN_EAST", "동쪽 끝 회전")})
    for i, x in enumerate(homes.values(), 1):
        n_named[x] = (f"VN_WB{i}", None)

    s_x = _fill([*cells.values(), q1["div"], q1["mrg"], up, *chargers.values(), east], 4.5)
    n_x = _fill([cells["S1"], *cells.values(), q1["div"], bf["mrg"], bf["div"], up, *homes.values(), east], 4.5)
    s = _lane(net, "VS", ys, s_x, s_named, eastbound=True)
    n = _lane(net, "VN", yn, n_x, n_named, eastbound=False)

    for x in [*cells.values(), q1["div"]]:   # 북 → 남 (셀 진입·서쪽 끝 회전·Q1 측선)
        net.edge(n[x], s[x])
    for x in (up, east):                     # 남 → 북
        net.edge(s[x], n[x])

    st = {}
    for c, x in cells.items():
        d = net.node(f"D_{c}", x, yds, "dock", f"{c} 북쪽 차체 도킹", f"ST-{c}-N")
        net.edge(s[x], d, both=True)
    w = net.node("W_Q1", q1["w"], yds, label="Q1 측선 대기")
    d = net.node("D_Q1", q1["d"], yds, "dock", "Q1 검사 투입", "ST-Q1-IN")
    e = net.node("E_Q1", q1["e"], yds, label="Q1 측선 출구")
    net.edge(s[q1["div"]], w); net.edge(w, d); net.edge(d, e); net.edge(e, s[q1["mrg"]])
    w = net.node("W_BF", bf["w"], ydn, label="BF 측선 대기")
    d = net.node("D_BF", bf["d"], ydn, "dock", "BF 차체 인수", "ST-BF-OUT")
    e = net.node("E_BF", bf["e"], ydn, label="BF 측선 출구")
    net.edge(n[bf["div"]], w); net.edge(w, d); net.edge(d, e); net.edge(e, n[bf["mrg"]])
    for i, (nid, x) in enumerate(homes.items(), 1):
        sid = f"ST-WAIT-B{i}"
        net.edge(n[x], net.node(nid, x, ydn, "park", f"차체 AGV 대기 {i}번", sid), both=True)
        st[sid] = (x, ydn)
    for i, (nid, x) in enumerate(chargers.items(), 1):
        sid = f"ST-CHB-{i}"
        net.edge(s[x], net.node(nid, x, yds, "charge", f"충전소 B {i}번", sid), both=True)
        st[sid] = (x, yds)
    return net, st


# ------------------------------------------------------------------ 부품 통로망

def parts_net() -> tuple[Net, dict[str, tuple]]:
    net = Net(PARTS)
    yn, ys, ydn, yds = 39.4, 42.4, 36.0, 45.8
    cells = {"S1": 11.1, "S2": 30.0, "S3": 48.9, "S4": 67.9}
    west, east = 5.0, 101.4
    kt, wh = 36.0, 8.0
    downs = {"KTD": 42.0, "S3D": 52.0, "S4D": 71.0}      # 북 → 남 (키팅대로 돌아가는 길)
    south_docks = {"D_WH": (wh, "ST-WH", "dock", "WH 부품창고 출고"),
                   "D_KT": (kt, "ST-KT", "dock", "KT 키트 적재"),
                   "D_CHA1": (87.0, "ST-CHA-1", "charge", "충전소 A 1번"),
                   "D_CHA2": (92.4, "ST-CHA-2", "charge", "충전소 A 2번"),
                   "D_WP1": (95.4, "ST-WAIT-P1", "park", "부품 AGV 대기 1번"),
                   "D_WP2": (98.4, "ST-WAIT-P2", "park", "부품 AGV 대기 2번")}
    root_names = {"D_WH": "PS_WH", "D_KT": "PS_KT", "D_CHA1": "PS_CH1", "D_CHA2": "PS_CH2",
                  "D_WP1": "PS_WP1", "D_WP2": "PS_WP2"}

    n_named = {x: (f"P_{c}", None) for c, x in cells.items()}
    n_named.update({west: ("PN_W", "서쪽 끝 회전"), east: ("PN_EAST", "동쪽 끝 회전")})
    n_named.update({x: (f"PN_{k}", None) for k, x in downs.items()})
    s_named = {x: (f"PS_{c}", f"{c}S 진입 교차로") for c, x in cells.items() if c in ("S1", "S2")}
    s_named.update({west: ("PS_W", "서쪽 끝 회전"), east: ("PS_EAST", "동쪽 끝 회전")})
    s_named.update({x: (f"PS_{k}", None) for k, x in downs.items()})
    for nid, (x, *_r) in south_docks.items():
        s_named[x] = (root_names[nid], "INT-01 키팅 출구 교차로" if nid == "D_KT" else None)

    n_x = _fill([west, *cells.values(), *downs.values(), east], 3.0)
    s_x = _fill([west, cells["S1"], cells["S2"], *downs.values(), east] + [v[0] for v in south_docks.values()], 3.0)
    n = _lane(net, "PN", yn, n_x, n_named, eastbound=True)
    # 키팅대 입구(INT-01): 입구 바로 앞·뒤 간선과 도크 간선이 한 구역
    ki = s_x.index(kt)
    zone_links = {(s_x[ki + 1], kt): "INT-01", (kt, s_x[ki - 1]): "INT-01"}
    s = _lane(net, "PS", ys, s_x, s_named, eastbound=False, zone_links=zone_links)

    net.edge(s[west], n[west])                     # 남 → 북: 서쪽 끝
    for c in ("S1", "S2"):                         # 남 → 북: S1S·S2S 건너 들어가기(그대로 동쪽으로 돌기도 함)
        net.edge(s[cells[c]], n[cells[c]])
    for x in [*downs.values(), east]:              # 북 → 남
        net.edge(n[x], s[x])

    st = {}
    for c, x in cells.items():
        d = net.node(f"D_{c}S", x, ydn, "dock", f"{c} 남쪽 키트 도킹", f"ST-{c}-S")
        net.edge(n[x], d, both=True)
    for nid, (x, sid, kind, label) in south_docks.items():
        net.edge(s[x], net.node(nid, x, yds, kind, label, sid), both=True,
                 zone="INT-01" if nid == "D_KT" else None)
        st[sid] = (x, yds)
    return net, st


# ------------------------------------------------------------------ 경로(FMS RouteFinder 와 같은 규칙)

def shortest(edges: list[dict], src: str, dst: str):
    out: dict[str, list] = {}
    for e in edges:
        out.setdefault(e["from_node"], []).append((e["to_node"], float(e["length_m"])))
        if e["direction"] == BOTH:
            out.setdefault(e["to_node"], []).append((e["from_node"], float(e["length_m"])))
    dist, prev, pq = {src: 0.0}, {}, [(0.0, src)]
    while pq:
        d, u = heapq.heappop(pq)
        if d > dist[u] + 1e-9:
            continue
        if u == dst:
            break
        for v, w in out.get(u, ()):
            nd = d + w
            known = dist.get(v)
            if known is None or nd < known - 1e-9:
                dist[v], prev[v] = nd, u
                heapq.heappush(pq, (nd, v))
            elif abs(nd - known) <= 1e-9 and u < prev[v]:
                prev[v] = u
    if dst not in dist:
        return None, math.inf
    path = [dst]
    while path[-1] != src:
        path.append(prev[path[-1]])
    return path[::-1], dist[dst]


# ------------------------------------------------------------------ 시트 만들기

def _load(name: str, src: Path) -> dict:
    return json.loads((src / f"{name}.json").read_text(encoding="utf-8"))


def build(src: Path = SRC, keep_parts: bool = False) -> dict[str, dict]:
    """바뀌는 시트 6개를 새로 만든다(시트 이름 → JSON 객체).

    keep_parts=True 면 부품 통로망은 옛 배치(양방향)를 그대로 둔다(부품만 되돌릴 때).
    """
    sheets = {name: _load(name, src) for name in CHANGED}
    nets_and_moves = [body_net()] + ([] if keep_parts else [parts_net()])
    nodes = [n for net, _ in nets_and_moves for n in net.nodes.values()]
    edges = [e for net, _ in nets_and_moves for e in net.edges]
    if keep_parts:
        nodes += [n for n in sheets["nodes"]["rows"] if n["network"] == PARTS]
        edges += [e for e in sheets["edges"]["rows"] if e["network"] == PARTS]
    moved = {sid: xy for _, mv in nets_and_moves for sid, xy in mv.items()}
    node_of_station = {n["station_id"]: n["node_id"] for n in nodes if n["station_id"]}

    sheets["nodes"]["rows"] = nodes
    sheets["edges"]["rows"] = edges

    for r in sheets["stations"]["rows"]:
        if r["station_id"] not in node_of_station:
            raise ValueError(f"새 지도에 스테이션 노드가 없다: {r['station_id']}")
        r["node_id"] = node_of_station[r["station_id"]]
        if r["station_id"] in moved:
            r["x"], r["y"] = (_num(v) for v in moved[r["station_id"]])

    for z in sheets["zones"]["rows"]:   # 충전소 B 를 동쪽 끝 남쪽(충전기 옆)으로
        if z["zone_id"] == "CH-B":
            z.update({"x": 126, "y": 22.3, "w": 6.5, "h": 3.5,
                      "note": "충전기 2기. T3-109: 단방향 순환로에서 동쪽 끝 남쪽으로 옮김"})

    stations = sheets["stations"]["rows"]
    cols = sheets["route_matrix"]["columns"]
    empty_col = next(c for c in cols if c.startswith("time_empty_s"))
    loaded_col = next(c for c in cols if c.startswith("time_loaded_s"))
    v_empty = float(empty_col.split("(")[1].split()[0])
    v_loaded = float(loaded_col.split("(")[1].split()[0])
    rm = []
    for a in stations:
        for b in stations:
            if a is b or a["agv_kind"] != b["agv_kind"]:
                continue
            path, length = shortest(edges, a["node_id"], b["node_id"])
            if path is None:
                raise ValueError(f"갈 수 없다: {a['station_id']} → {b['station_id']}")
            rm.append({"from_station": a["station_id"], "to_station": b["station_id"], "network": a["agv_kind"],
                       "length_m": _num(round(length, 1)), empty_col: _half_up(length / v_empty),
                       loaded_col: _half_up(length / v_loaded), "node_path": " → ".join(path)})
    rm.sort(key=lambda r: (r["from_station"], r["to_station"]))
    sheets["route_matrix"]["rows"] = rm

    by_pair = {(r["from_station"], r["to_station"]): r["length_m"] for r in rm}
    for r in sheets["routes"]["rows"]:
        key = (r["from_station"], r["to_station"])
        if key in by_pair:
            r["length_m"] = by_pair[key]
        r["direction"] = "단방향 순환" if key in by_pair else "단방향"
        if r["route_id"] == "R-B01":
            r["note"] = "길이 = 단방향 순환로를 따라 잰 거리(T3-109 생성기, 3D 레이아웃 좌표)"
        if r["route_id"] == "R-P01":
            r["note"] = "단방향 순환로: 키팅대에서 남쪽 차선(서쪽으로) → S1S 건너 들어가기 (T3-109)"
    return sheets


def dumps(obj: dict) -> str:
    return json.dumps(obj, ensure_ascii=False, indent=2) + "\n"


def main(argv: list[str] | None = None) -> int:
    p = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    p.add_argument("--src", type=Path, default=SRC)
    p.add_argument("--out", type=Path, default=OUT)
    p.add_argument("--check", action="store_true", help="쓰지 않고 저장된 파일과 같은지만 본다")
    p.add_argument("--keep-parts", action="store_true", help="부품 통로망은 옛 배치(양방향) 그대로 둔다")
    args = p.parse_args(argv)
    sheets = build(args.src, keep_parts=args.keep_parts)
    files = {f"{k}.json": dumps(v) for k, v in sheets.items()}
    for path in sorted(args.src.glob("*.json")):
        if path.name not in files:
            files[path.name] = path.read_text(encoding="utf-8")
    if args.check:
        stale = [n for n, text in files.items()
                 if not (args.out / n).is_file() or (args.out / n).read_text(encoding="utf-8") != text]
        for n in stale:
            print(f"다름: {n}")
        return 1 if stale else 0
    args.out.mkdir(parents=True, exist_ok=True)
    for n, text in files.items():
        (args.out / n).write_text(text, encoding="utf-8")
    print(f"{len(files)}개 파일을 {args.out} 에 썼다")
    return 0


if __name__ == "__main__":
    sys.exit(main())
