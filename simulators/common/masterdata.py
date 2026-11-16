"""기준정보 JSON(docs/design/master-data/)을 읽는다. 시뮬레이터 공통.

각 시트는 {"sheet", "columns", "rows"} 형식이다. 값은 코드에 박지 않고 여기서 읽는다.
"""
import json
from dataclasses import dataclass, field
from pathlib import Path

DEFAULT_DIR = Path(__file__).resolve().parents[2] / "docs" / "design" / "master-data"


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


@dataclass(frozen=True)
class AgvSpec:
    agv_id: str
    agv_kind: str
    home_station: str
    charge_zone: str | None
    speed_empty_mps: float
    speed_loaded_mps: float


@dataclass
class MasterData:
    agvs: list
    nodes: dict
    stations: dict
    edge_length: dict = field(default_factory=dict)  # (from, to) -> m, 양방향 모두 들어 있다
    settings: dict = field(default_factory=dict)  # 운영 기준 시트 item -> value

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
        r["station_id"]: Station(r["station_id"], r["station_type"], r.get("agv_kind"), r.get("node_id"))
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
    return MasterData(agvs, nodes, stations, edge_length, settings)
