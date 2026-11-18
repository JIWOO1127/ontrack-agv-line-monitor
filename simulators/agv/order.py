"""VDA 주문의 읽기 전용 검증·base 이어붙이기. 네트워크/시계/배차 판단 없음."""
import copy
import json
from dataclasses import dataclass


def signature(value):
    return json.dumps(value, sort_keys=True, separators=(",", ":"), ensure_ascii=False)


def uint32(value, even=False):
    return (isinstance(value, int) and not isinstance(value, bool)
            and 0 <= value < 2**32 and (not even or value % 2 == 0))


@dataclass
class OrderPlan:
    order_id: str
    update: int
    nodes: list
    edges: list

    @classmethod
    def parse(cls, data, master):
        if not isinstance(data.get("orderId"), str) or not data["orderId"]:
            raise ValueError("orderId 문자열이 필요하다")
        if not uint32(data.get("orderUpdateId")):
            raise ValueError("orderUpdateId는 UInt32여야 한다")
        nodes, edges = copy.deepcopy(data.get("nodes")), copy.deepcopy(data.get("edges"))
        if not isinstance(nodes, list) or not nodes or any(not isinstance(n, dict) for n in nodes):
            raise ValueError("nodes는 비어 있지 않은 객체 배열이어야 한다")
        if any(not uint32(n.get("sequenceId"), even=True) for n in nodes):
            raise ValueError("노드 sequenceId는 UInt32 짝수여야 한다")
        nodes.sort(key=lambda n: n["sequenceId"])
        start = nodes[0]["sequenceId"]
        if [n["sequenceId"] for n in nodes] != list(range(start, start+2*len(nodes), 2)):
            raise ValueError("노드 sequenceId는 중복 없이 2씩 증가해야 한다")
        if any(not isinstance(n.get("nodeId"), str) or n["nodeId"] not in master.nodes for n in nodes):
            raise ValueError("기준정보에 없는 nodeId")
        if not isinstance(edges, list) or len(edges) != len(nodes)-1 or any(not isinstance(e, dict) for e in edges):
            raise ValueError("nodes에 대응하는 edges 배열이 필요하다")
        if any(not uint32(e.get("sequenceId")) for e in edges):
            raise ValueError("간선 sequenceId는 UInt32여야 한다")
        edges.sort(key=lambda e: e["sequenceId"])
        horizon = False
        actions = set()
        for i, n in enumerate(nodes):
            if not isinstance(n.get("released"), bool):
                raise ValueError("released는 boolean이어야 한다")
            if i == 0 and not n["released"]:
                raise ValueError("첫 노드는 base여야 한다")
            if horizon and n["released"]:
                raise ValueError("base는 연속된 prefix여야 한다")
            horizon |= not n["released"]
            if not isinstance(n.get("actions", []), list):
                raise ValueError("노드 actions 배열이 필요하다")
            n.setdefault("actions", [])
            for action in n["actions"]:
                if not isinstance(action, dict):
                    raise ValueError("action 객체가 필요하다")
                aid = action.get("actionId")
                if not isinstance(aid, str) or not aid.strip() or aid in actions:
                    raise ValueError("주문 내 actionId는 비어 있지 않은 고유 문자열이어야 한다")
                actions.add(aid)
                if action.get("actionType") not in {"pick", "drop"} or action.get("blockingType") != "HARD":
                    raise ValueError("노드 액션은 pick/drop, blockingType=HARD만 지원한다")
                params = action.get("actionParameters", [])
                if not isinstance(params, list):
                    raise ValueError("actionParameters 배열이 필요하다")
                keys = set()
                for p in params:
                    if not isinstance(p, dict) or p.get("key") not in {"loadId", "loadType"} or p["key"] in keys:
                        raise ValueError("지원하지 않거나 중복된 액션 매개변수")
                    if not isinstance(p.get("value"), str) or not p["value"].strip():
                        raise ValueError("load 매개변수는 비어 있지 않은 문자열이어야 한다")
                    keys.add(p["key"])
                values = {p["key"]: p["value"] for p in params}
                if "loadId" not in values or (action["actionType"] == "pick" and values.get("loadType") not in {'BODY', 'KIT'}):
                    raise ValueError("pick은 loadId/loadType=BODY 또는 KIT, drop은 loadId가 필요하다")
                if 'loadType' in values and values['loadType'] not in {'BODY', 'KIT'}:
                    raise ValueError("단일 BODY/KIT 적재만 지원한다")
            if i:
                e = edges[i-1]
                if (e["sequenceId"] != n["sequenceId"]-1 or e.get("startNodeId") != nodes[i-1]["nodeId"]
                        or e.get("endNodeId") != n["nodeId"] or not isinstance(e.get("edgeId"), str)
                        or not e["edgeId"] or (e["startNodeId"], e["endNodeId"]) not in master.edge_length):
                    raise ValueError("없는 간선 또는 간선 sequence/식별자/경로 오류")
                if not isinstance(e.get("released"), bool) or e["released"] != n["released"]:
                    raise ValueError("간선과 도착 노드의 base/horizon이 다르다")
                if e.get("actions", []) != []:
                    raise ValueError("간선 액션은 지원하지 않는다")
                e.setdefault("actions", [])
        return cls(data["orderId"], data["orderUpdateId"], nodes, edges)

    @classmethod
    def legacy(cls, order_id, path, update, offset, master):
        return cls.parse({"orderId": order_id, "orderUpdateId": update,
            "nodes": [{"nodeId": n, "sequenceId": offset+2*i, "released": True, "actions": []}
                      for i, n in enumerate(path)],
            "edges": [{"edgeId": f"{a}->{b}", "sequenceId": offset+2*i+1, "startNodeId": a,
                       "endNodeId": b, "released": True, "actions": []}
                      for i, (a, b) in enumerate(zip(path, path[1:]))]}, master)

    @property
    def path(self):
        return [n["nodeId"] for n in self.nodes]

    @property
    def base_end(self):
        return max(i for i, n in enumerate(self.nodes) if n["released"])

    @property
    def explicit(self):
        return any(n["actions"] or not n["released"] for n in self.nodes)

    @property
    def fingerprint(self):
        return signature({"nodes": self.nodes, "edges": self.edges})

    def stitched(self, update):
        end = self.base_end
        if update.nodes[0] != self.nodes[end]:
            raise ValueError("갱신 첫 노드는 기존 base 끝 노드와 내용/sequence가 같아야 한다")
        return OrderPlan(self.order_id, update.update,
                         copy.deepcopy(self.nodes[:end]+update.nodes),
                         copy.deepcopy(self.edges[:end]+update.edges))

    def action_definitions(self):
        return {a["actionId"]: (a, signature(a))
                for n in self.nodes for a in n["actions"]}

    def action_locations(self):
        return {a["actionId"]: (n["nodeId"], n["sequenceId"])
                for n in self.nodes for a in n["actions"]}
