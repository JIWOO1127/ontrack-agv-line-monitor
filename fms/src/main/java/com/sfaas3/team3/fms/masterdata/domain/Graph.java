package com.sfaas3.team3.fms.masterdata.domain;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 노드·간선 그래프(불변). 순수 Java. */
public final class Graph {
    private final Set<String> nodes;
    private final Map<String, List<Edge>> out;

    private Graph(Set<String> nodes, Map<String, List<Edge>> out) {
        this.nodes = Collections.unmodifiableSet(nodes);
        this.out = out;
    }

    public boolean hasNode(String id) {
        return nodes.contains(id);
    }

    public Set<String> nodes() {
        return nodes;
    }

    public List<Edge> edgesFrom(String node) {
        return out.getOrDefault(node, List.of());
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private final Set<String> nodes = new LinkedHashSet<>();
        private final Map<String, List<Edge>> out = new LinkedHashMap<>();

        public Builder addNode(String id) {
            nodes.add(id);
            return this;
        }

        public Builder addEdge(Edge e) {
            nodes.add(e.from());
            nodes.add(e.to());
            out.computeIfAbsent(e.from(), k -> new ArrayList<>()).add(e);
            return this;
        }

        public Builder addEdge(String from, String to, double lengthM, String network) {
            return addEdge(new Edge(from, to, lengthM, network));
        }

        /** 양방향 통로(두 방향 간선 추가). */
        public Builder addBidirectional(String a, String b, double lengthM, String network) {
            addEdge(a, b, lengthM, network);
            return addEdge(b, a, lengthM, network);
        }

        public Graph build() {
            Map<String, List<Edge>> frozen = new LinkedHashMap<>();
            out.forEach((k, v) -> frozen.put(k, List.copyOf(v)));
            return new Graph(new LinkedHashSet<>(nodes), frozen);
        }
    }
}
