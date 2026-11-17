package com.sfaas3.team3.fms.route.domain;

import com.sfaas3.team3.fms.masterdata.domain.Edge;
import com.sfaas3.team3.fms.masterdata.domain.Graph;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;

/**
 * 같은 통로망 안의 최단 경로(Dijkstra). 순수 Java, 결정적.
 *
 * <p>같은 길이의 경로가 여럿이면 직전 노드 ID 가 사전순으로 작은 쪽을 고른다. 팀의 `route_matrix.json`
 * 이 다른 동률 규칙을 쓰면(이 파일은 아직 받지 못했다) 단계 1 검증에서 드러나므로 그때 맞춘다.
 */
public final class RouteFinder {
    private static final double EPS = 1e-9;

    private record Entry(double dist, String node) {}

    private final Graph graph;

    public RouteFinder(Graph graph) {
        this.graph = graph;
    }

    /**
     * @param network 이 통로망의 간선만 쓴다(null 이면 전체). 간선의 network 가 null 이면 항상 허용.
     * @throws RouteException.UnknownNode 출발/도착 노드가 그래프에 없음
     * @throws RouteException.NoRoute     이어진 경로가 없음
     */
    public Route find(String from, String to, String network) {
        if (!graph.hasNode(from)) {
            throw new RouteException.UnknownNode(from);
        }
        if (!graph.hasNode(to)) {
            throw new RouteException.UnknownNode(to);
        }
        if (from.equals(to)) {
            return new Route(List.of(from), 0.0, List.of(0.0));
        }
        Map<String, Double> dist = new HashMap<>();
        Map<String, String> prev = new HashMap<>();
        PriorityQueue<Entry> pq = new PriorityQueue<>((a, b) -> {
            int c = Double.compare(a.dist(), b.dist());
            return c != 0 ? c : a.node().compareTo(b.node());
        });
        dist.put(from, 0.0);
        pq.add(new Entry(0.0, from));
        while (!pq.isEmpty()) {
            Entry cur = pq.poll();
            String u = cur.node();
            if (cur.dist() > dist.get(u) + EPS) {
                continue; // 오래된 항목
            }
            if (u.equals(to)) {
                break;
            }
            for (Edge e : graph.edgesFrom(u)) {
                if (network != null && e.network() != null && !network.equals(e.network())) {
                    continue;
                }
                String v = e.to();
                double nd = cur.dist() + e.lengthM();
                Double known = dist.get(v);
                if (known == null || nd < known - EPS) {
                    dist.put(v, nd);
                    prev.put(v, u);
                    pq.add(new Entry(nd, v));
                } else if (Math.abs(nd - known) <= EPS && u.compareTo(prev.get(v)) < 0) {
                    prev.put(v, u); // 동률: 직전 노드 ID 가 작은 쪽
                }
            }
        }
        if (!dist.containsKey(to)) {
            throw new RouteException.NoRoute(from, to);
        }
        List<String> path = new ArrayList<>();
        for (String n = to; n != null; n = prev.get(n)) {
            path.add(n);
        }
        Collections.reverse(path);
        List<Double> offsets = new ArrayList<>();
        for (String n : path) {
            offsets.add(dist.get(n));
        }
        return new Route(path, dist.get(to), offsets);
    }
}
