package com.sfaas3.team3.fms.traffic.domain;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * 기다림 그래프(대기자 → 그 자원을 잡은 AGV)에서 순환(교착 의심)을 찾는다. 순수 Java.
 *
 * <p>순환에 든 AGV 는 모두 기다리는 중이다(순환의 모든 구성원에게 나가는 간선이 있기 때문). 움직이는 AGV 를 기다리는
 * 것은 순환이 아니다. 결과는 입력 순서와 상관없이 같다: 각 순환은 AGV ID 오름차순, 순환 목록은 첫 ID 오름차순.
 */
public final class DeadlockDetector {
    private DeadlockDetector() {}

    /**
     * @param waitsFor 대기자 → 기다리는 대상 AGV 들. null ID 와 자기 자신을 기다리는 간선은 무시한다
     * @return 크기 2 이상의 강연결 요소(= 서로 기다리는 AGV 묶음). 없으면 빈 목록
     * @throws IllegalArgumentException waitsFor 가 null 일 때
     */
    public static List<List<String>> findCycles(Map<String, ? extends Collection<String>> waitsFor) {
        if (waitsFor == null) {
            throw new IllegalArgumentException("waitsFor 가 null 이다");
        }
        // 입력 순서에 결과가 흔들리지 않게 정렬된 사본으로 옮긴다.
        TreeMap<String, TreeSet<String>> g = new TreeMap<>();
        for (Map.Entry<String, ? extends Collection<String>> e : waitsFor.entrySet()) {
            if (e.getKey() == null) {
                continue;
            }
            TreeSet<String> out = g.computeIfAbsent(e.getKey(), k -> new TreeSet<>());
            if (e.getValue() == null) {
                continue;
            }
            for (String to : e.getValue()) {
                if (to != null && !to.equals(e.getKey())) {
                    out.add(to);
                    g.computeIfAbsent(to, k -> new TreeSet<>());
                }
            }
        }
        Tarjan t = new Tarjan(g);
        for (String v : g.keySet()) {
            if (!t.index.containsKey(v)) {
                t.visit(v);
            }
        }
        List<List<String>> cycles = new ArrayList<>(t.found);
        cycles.sort(Comparator.comparing(c -> c.get(0)));
        return cycles;
    }

    /** Tarjan 강연결 요소. 대상은 AGV 대수(몇 대)라 재귀 깊이는 문제가 되지 않는다. */
    private static final class Tarjan {
        final Map<String, TreeSet<String>> g;
        final Map<String, Integer> index = new HashMap<>();
        final Map<String, Integer> low = new HashMap<>();
        final Deque<String> stack = new ArrayDeque<>();
        final java.util.Set<String> onStack = new java.util.HashSet<>();
        final List<List<String>> found = new ArrayList<>();
        int next = 0;

        Tarjan(Map<String, TreeSet<String>> g) {
            this.g = g;
        }

        void visit(String v) {
            index.put(v, next);
            low.put(v, next);
            next++;
            stack.push(v);
            onStack.add(v);
            for (String w : g.get(v)) {
                if (!index.containsKey(w)) {
                    visit(w);
                    low.put(v, Math.min(low.get(v), low.get(w)));
                } else if (onStack.contains(w)) {
                    low.put(v, Math.min(low.get(v), index.get(w)));
                }
            }
            if (Objects.equals(low.get(v), index.get(v))) {
                TreeSet<String> component = new TreeSet<>();
                String w;
                do {
                    w = stack.pop();
                    onStack.remove(w);
                    component.add(w);
                } while (!w.equals(v));
                if (component.size() > 1) {
                    found.add(List.copyOf(component));
                }
            }
        }
    }
}
