"""기준정보 JSON(docs/design/master-data/)을 읽는다. 시뮬레이터 공통.

각 시트는 {"sheet", "columns", "rows"} 형식이다. 값은 코드에 박지 않고 여기서 읽는다.
"""
import json
from dataclasses import dataclass, field
from pathlib import Path

DEFAULT_DIR = Path(__file__).resolve().parents[2] / "docs" / "design" / "master-data"
# 실행(CLI) 기본 지도: 단방향 순환로 (T3-115, ADR-0023). load()의 기본값(DEFAULT_DIR)은 시험이 쓰므로 그대로 둔다
LOOP_DIR = Path(__file__).resolve().parents[2] / "docs" / "design" / "master-data-loop"


@dataclass(frozen=True)
class Node:
    node_id: str
    x: float
    y: float
    kind: str
    network: str
    station_id: str | None


@dataclass(frozen=True)
class Station:
    station_id: str
    station_type: str
    agv_kind: str | None
    node_id: str | None
    zone_id: str | None = None


@dataclass(frozen=True)
class AgvSpec:
    agv_id: str
    agv_kind: str
    home_station: str
    charge_zone: str | None
    speed_empty_mps: float
    speed_loaded_mps: float


@dataclass(frozen=True)
class Zone:
    zone_id: str
    zone_type: str
    seq: int | None
    cycle_sec: float | None  # 시트에 숫자가 없으면(IN·BF·OUT·S4 의 "사양별 셀과 같음") None


@dataclass(frozen=True)
class Spec:
    spec_code: str
    default_cell: str | None  # "없음" 이면 None (CHASSIS)
    overflow_cell: str | None


@dataclass
class MasterData:
    agvs: list
    nodes: dict
    stations: dict
    edge_length: dict = field(default_factory=dict)  # (from, to) -> m, 양방향 모두 들어 있다
    settings: dict = field(default_factory=dict)  # 운영 기준 시트 item -> value
    zones: dict = field(default_factory=dict)  # zone_id -> Zone (생산 시뮬레이터)
    specs: dict = field(default_factory=dict)  # spec_code -> Spec
    equipment_by_zone: dict = field(default_factory=dict)  # zone_id -> [(equip_id, material)] 시트 순서
    kit_per_vehicle: dict = field(default_factory=dict)  # spec_code -> (kit_code, 대수당 개수)
    initial_stock: dict = field(default_factory=dict)  # (zone_id, kit_code) -> 처음 재고

    def setting(self, item: str, default=None):
        return self.settings.get(item, default)

    def station_of_node(self, node_id: str):
        n = self.nodes.get(node_id)
        return self.stations.get(n.station_id) if n and n.station_id else None


def _rows(directory: Path, name: str) -> list:
    with open(directory / name, encoding="utf-8") as f:
        return json.load(f)["rows"]


def load(directory=None) -> MasterData:
    d = Path(directory) if directory else DEFAULT_DIR
    nodes = {
        r["node_id"]: Node(r["node_id"], float(r["x"]), float(r["y"]), r["kind"], r["network"], r["station_id"])
        for r in _rows(d, "nodes.json")
    }
    stations = {
        r["station_id"]: Station(r["station_id"], r["station_type"], r.get("agv_kind"), r.get("node_id"),
                           r.get("zone_id"))
        for r in _rows(d, "stations.json")
    }
    edge_length = {}
    for r in _rows(d, "edges.json"):
        a, b, length = r["from_node"], r["to_node"], float(r["length_m"])
        if a not in nodes or b not in nodes:
            raise ValueError(f"간선의 노드가 없다: {a} -> {b}")
        edge_length[(a, b)] = length
        if r["direction"] == "양방향":
            edge_length[(b, a)] = length
    agvs = [
        AgvSpec(r["agv_id"], r["agv_kind"], r["home_station"], r.get("charge_zone"),
                float(r["speed_empty_mps"]), float(r["speed_loaded_mps"]))
        for r in _rows(d, "agvs.json")
    ]
    settings = {r["item"]: r["value"] for r in _rows(d, "settings.json")}
    for a in agvs:
        st = stations.get(a.home_station)
        if st is None or st.node_id not in nodes:
            raise ValueError(f"{a.agv_id}: 대기 스테이션 {a.home_station} 의 노드를 모른다")
    zones = {}
    for r in _rows(d, "zones.json"):
        cycle = r.get("cycle_sec")
        zones[r["zone_id"]] = Zone(r["zone_id"], r["zone_type"], r.get("seq"),
                                   float(cycle) if isinstance(cycle, (int, float)) else None)
    specs = {}
    for r in _rows(d, "specs.json"):
        cell = r["default_cell"]
        over = r["overflow_cell"]
        specs[r["spec_code"]] = Spec(r["spec_code"], None if cell == "없음" else cell,
                                     None if over == "없음" else over)
    equipment_by_zone = {}
    for r in _rows(d, "equipment.json"):
        equipment_by_zone.setdefault(r["zone_id"], []).append((r["equip_id"], r.get("material")))
    kit_per_vehicle = {r["spec_code"]: (r["kit_code"], int(r["per_vehicle"])) for r in _rows(d, "kits.json")}
    initial_stock = {(r["zone_id"], r["kit_code"]): int(r["init_stock"]) for r in _rows(d, "inventory_policy.json")}
    return MasterData(agvs, nodes, stations, edge_length, settings, zones, specs, equipment_by_zone,
                      kit_per_vehicle, initial_stock)
