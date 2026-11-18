package com.sfaas3.team3.fms.traffic.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class DeadlockDetectorTest {

    private static Map<String, Set<String>> graph(String... edges) {
        Map<String, Set<String>> g = new LinkedHashMap<>();
        for (String e : edges) {
            String[] p = e.split(">");
            g.computeIfAbsent(p[0], k -> new java.util.LinkedHashSet<>()).add(p[1]);
        }
        return g;
    }

    @Test
    void noWaitsMeansNoCycle() {
        assertEquals(List.of(), DeadlockDetector.findCycles(Map.of()));
    }

    @Test
    void chainOfWaitsIsNotADeadlock() {
        // A 는 B 를, B 는 C 를 기다린다. C 는 움직일 수 있으므로 순환이 아니다.
        assertEquals(List.of(), DeadlockDetector.findCycles(graph("A>B", "B>C")));
    }

    @Test
    void headOnPairIsOneCycle() {
        // 정면 충돌: 서로 상대가 잡은 노드를 기다린다.
        assertEquals(List.of(List.of("A", "B")), DeadlockDetector.findCycles(graph("A>B", "B>A")));
    }

    @Test
    void threeWayRingIsOneCycleSortedMembers() {
        assertEquals(List.of(List.of("A", "B", "C")),
                DeadlockDetector.findCycles(graph("C>A", "A>B", "B>C")));
    }

    @Test
    void tailWaitingOnACycleIsNotPartOfIt() {
        // D 는 순환 밖에서 A 를 기다리기만 한다. 순환의 구성원이 아니다.
        assertEquals(List.of(List.of("A", "B")),
                DeadlockDetector.findCycles(graph("A>B", "B>A", "D>A")));
    }

    @Test
    void twoSeparateCyclesAreBothReportedInStableOrder() {
        assertEquals(List.of(List.of("A", "B"), List.of("X", "Y")),
                DeadlockDetector.findCycles(graph("Y>X", "X>Y", "B>A", "A>B")));
    }

    @Test
    void waitingForYourselfIsIgnored() {
        // 자기 자신이 잡은 것을 기다리는 일은 순환이 아니다(호출하는 쪽이 걸러야 하지만 방어한다).
        assertEquals(List.of(), DeadlockDetector.findCycles(graph("A>A")));
    }

    @Test
    void sameInputGivesSameOutputRegardlessOfInsertionOrder() {
        List<List<String>> first = DeadlockDetector.findCycles(graph("A>B", "B>C", "C>A"));
        List<List<String>> second = DeadlockDetector.findCycles(graph("C>A", "B>C", "A>B"));
        assertEquals(first, second);
    }

    @Test
    void nullGraphIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> DeadlockDetector.findCycles(null));
    }

    @Test
    void nullAgvIdsAreIgnored() {
        Map<String, Set<String>> g = new LinkedHashMap<>();
        g.put("A", new java.util.LinkedHashSet<>(java.util.Arrays.asList("B", null)));
        g.put("B", Set.of("A"));
        assertEquals(List.of(List.of("A", "B")), DeadlockDetector.findCycles(g));
    }
}
