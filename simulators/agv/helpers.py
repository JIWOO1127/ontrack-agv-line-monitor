"""시험용 도구: 기준정보 그래프에서 최단 경로를 만든다(FMS 가 order 를 만들 때와 같은 일)."""
import heapq


def shortest_path(master, start, goal):
    dist, prev, heap = {start: 0.0}, {}, [(0.0, start)]
    while heap:
        d, u = heapq.heappop(heap)
        if u == goal:
            break
        if d > dist.get(u, float("inf")):
            continue
        for (a, b), w in master.edge_length.items():
            if a == u and d + w < dist.get(b, float("inf")):
                dist[b], prev[b] = d + w, u
                heapq.heappush(heap, (d + w, b))
    path = [goal]
    while path[-1] != start:
        path.append(prev[path[-1]])
    return path[::-1]


def join(first, second):
    """출발지→픽업 경로와 픽업→도착지 경로를 이어 하나의 order 경로로(픽업 노드는 한 번만)."""
    return first + second[1:]


def vda_order(agv_id, order_id, path):
    """FMS(VdaOrderBuilder)가 보내는 것과 같은 모양: 노드·간선만, actions 는 비어 있다."""
    nodes = [{"nodeId": n, "sequenceId": 2 * i, "released": True, "actions": []} for i, n in enumerate(path)]
    edges = [{"edgeId": f"{a}->{b}", "sequenceId": 2 * i + 1, "released": True, "startNodeId": a,
              "endNodeId": b, "actions": []} for i, (a, b) in enumerate(zip(path, path[1:]))]
    return {"headerId": 1, "timestamp": "2026-11-16T01:00:00.000Z", "version": "2.1.0",
            "manufacturer": "ontrack", "serialNumber": agv_id, "orderId": order_id,
            "orderUpdateId": 0, "nodes": nodes, "edges": edges}
