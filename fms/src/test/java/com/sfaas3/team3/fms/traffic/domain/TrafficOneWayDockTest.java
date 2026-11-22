package com.sfaas3.team3.fms.traffic.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sfaas3.team3.fms.traffic.domain.TrafficManager.Grant;
import com.sfaas3.team3.fms.traffic.domain.TrafficManager.WaitReason;
import com.sfaas3.team3.fms.traffic.domain.TrafficManager.Waiting;
import com.sfaas3.team3.fms.traffic.domain.TrafficMap.LinkSpec;
import com.sfaas3.team3.fms.traffic.domain.TrafficMap.NodeSpec;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * 교차로 정지 금지(T3-109, ADR-0023). 단방향 차선 L0→L1→L2→L3→L4 에 막다른 도크 D 가 L2 에 붙어 있다(양방향 곁가지).
 * L2 는 들어오는 길(L1·D)과 나가는 길(L3·D)이 둘씩이라 정지 금지 노드다.
 *
 * <p>11/21 유형의 2대 원: 도크 안 X 가 나가려 하고, Y 가 그 도크로 들어오려 한다. 규칙이 없으면 Y 가 L2 를 잡고 서서
 * X 는 L2 를, Y 는 D 를 서로 기다린다. 규칙이 있으면 Y 는 L1 에서 기다리고 X 가 먼저 나간다.
 */
class TrafficOneWayDockTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-22T00:00:00Z"), ZoneOffset.UTC);

    private static TrafficMap lane() {
        List<NodeSpec> nodes = List.of(new NodeSpec("L0", "aisle"), new NodeSpec("L1", "aisle"),
                new NodeSpec("L2", "aisle"), new NodeSpec("L3", "aisle"), new NodeSpec("L4", "aisle"),
                new NodeSpec("D", "dock"));
        List<LinkSpec> links = List.of(oneWay("L0", "L1"), oneWay("L1", "L2"), oneWay("L2", "L3"), oneWay("L3", "L4"),
                new LinkSpec("L2", "D", "N", null, true));
        return TrafficMap.of(nodes, links, TrafficMap.DEFAULT_MULTI_OCCUPANCY_KINDS);
    }

    private static LinkSpec oneWay(String from, String to) {
        return new LinkSpec(from, to, "N", null, false);
    }

    /** 허가받은 만큼만 움직이는 작은 시뮬레이터. */
    private static final class Fleet {
        final ReservationTrafficManager tm;
        final Map<String, List<String>> path = new HashMap<>();
        final Map<String, Integer> idx = new HashMap<>();
        final Map<String, Integer> granted = new HashMap<>();

        Fleet(ReservationTrafficManager tm) {
            this.tm = tm;
        }

        void park(String agv, String node) {
            path.put(agv, List.of(node));
            idx.put(agv, 0);
            apply(tm.onReport(agv, node));
        }

        void go(String agv, String... nodes) {
            path.put(agv, List.of(nodes));
            idx.put(agv, 0);
            Grant g = tm.request(agv, "O-" + agv, List.of(nodes));
            granted.put(agv, g.grantedCount());
        }

        void apply(List<Grant> changed) {
            for (Grant g : changed) {
                granted.put(g.agvId(), g.grantedCount());
            }
        }

        boolean canMove(String agv) {
            return idx.get(agv) + 1 < granted.getOrDefault(agv, 0) && idx.get(agv) + 1 < path.get(agv).size();
        }

        void move(String agv) {
            assertTrue(canMove(agv), agv + " 는 허가받은 곳 밖으로 갈 수 없다");
            idx.merge(agv, 1, Integer::sum);
            apply(tm.onReport(agv, at(agv)));
        }

        String at(String agv) {
            return path.get(agv).get(idx.get(agv));
        }
    }

    @Test
    void theEnteringAgvWaitsBeforeTheDockEntranceAndTheLeavingOneGoesFirst() {
        ReservationTrafficManager tm = new ReservationTrafficManager(lane(), CLOCK, Duration.ofSeconds(3), 2);
        Fleet f = new Fleet(tm);
        f.park("X", "D"); // 도크에서 일을 마치고 서 있다(아직 다음 일 없음)
        f.park("Y", "L0");
        f.go("Y", "L0", "L1", "L2", "D");
        assertEquals(2, f.granted.get("Y"), "L2 는 정지 금지라 D 까지 한꺼번에 못 잡으면 L1 까지만");
        f.move("Y"); // L1
        assertEquals("L1", f.at("Y"));
        assertEquals(2, f.granted.get("Y"), "도크에 X 가 있는 동안 입구 L2 에 올라서지 않는다");

        Waiting w = tm.waiting().get(0);
        assertEquals("Y", w.agvId());
        assertEquals(WaitReason.NODE_HELD, w.reason(), "교착이 아니라 그냥 기다림");
        assertEquals("L1", w.atNode());
        assertEquals(Set.of("X"), w.blockedBy());

        f.go("X", "D", "L2", "L3");
        assertEquals(3, f.granted.get("X"), "나가는 X 는 L2 를 지나 L3 까지 한꺼번에 받는다");
        f.move("X"); // L2
        assertEquals(2, f.granted.get("Y"), "X 가 아직 L2 에 있다");
        f.move("X"); // L3: D 와 L2 가 비었다
        assertEquals(4, f.granted.get("Y"), "Y 는 L2 를 지나 D 까지 한꺼번에 받는다");
        f.move("Y");
        f.move("Y");
        assertEquals("D", f.at("Y"));
        assertEquals("L3", f.at("X"));
        assertEquals(List.of(), tm.waiting());
        assertEquals(0, tm.grantViolations());
    }

    @Test
    void theBundleThroughANoStopNodeIsGrantedEvenBeyondTheLookahead() {
        ReservationTrafficManager tm = new ReservationTrafficManager(lane(), CLOCK, Duration.ofSeconds(3), 1);
        Fleet f = new Fleet(tm);
        f.park("Y", "L0");
        f.go("Y", "L0", "L1", "L2", "L3", "L4");
        assertEquals(2, f.granted.get("Y"), "lookahead 1: L1 까지");
        f.move("Y"); // L1
        assertEquals(4, f.granted.get("Y"), "L2 는 정지 금지라 다음 정지 가능 노드 L3 까지 묶어서 준다(lookahead 1 을 넘어도)");
        f.move("Y"); // L2
        f.move("Y"); // L3
        assertEquals(5, f.granted.get("Y"));
    }

    /** 순환로 R0→R1→R2→R3→R4→R5→R0, 도크 D 는 R1 에 붙은 양방향 곁가지(R1 은 정지 금지). */
    private static TrafficMap ring() {
        List<NodeSpec> nodes = List.of(new NodeSpec("R0", "aisle"), new NodeSpec("R1", "aisle"),
                new NodeSpec("R2", "aisle"), new NodeSpec("R3", "aisle"), new NodeSpec("R4", "aisle"),
                new NodeSpec("R5", "aisle"), new NodeSpec("D", "dock"));
        List<LinkSpec> links = List.of(oneWay("R0", "R1"), oneWay("R1", "R2"), oneWay("R2", "R3"), oneWay("R3", "R4"),
                oneWay("R4", "R5"), oneWay("R5", "R0"), new LinkSpec("R1", "D", "N", null, true));
        return TrafficMap.of(nodes, links, TrafficMap.DEFAULT_MULTI_OCCUPANCY_KINDS);
    }

    @Test
    void aFollowerOnTheSameOneWayLaneIsNotRefusedByTheAvoidanceCheck() {
        // 스트레스 시험에서 찾은 멈춤: X 는 도크에서 나와 Y 를 뒤따르고, Y 는 한 바퀴 돌아 X 가 있던 도크로 간다.
        // 남은 경로 전체를 보는 회피 검사는 "X 는 앞의 Y 를, Y 는 먼 앞날 도크의 X 를 기다림"을 원으로 보고 둘 다 거절했다.
        ReservationTrafficManager tm = new ReservationTrafficManager(ring(), CLOCK, Duration.ofSeconds(3), 2);
        Fleet f = new Fleet(tm);
        f.park("X", "D");
        f.park("Y", "R3");
        f.go("Y", "R3", "R4", "R5", "R0", "R1", "D");
        f.go("X", "D", "R1", "R2", "R3", "R4");
        assertTrue(f.canMove("X"), "X 의 앞길(R1·R2)은 비어 있다: " + tm.waiting());
        for (int i = 0; i < 50 && (f.canMove("X") || f.canMove("Y")); i++) {
            f.move(f.canMove("Y") ? "Y" : "X");
        }
        assertEquals("D", f.at("Y"));
        assertEquals("R4", f.at("X"));
        assertEquals(List.of(), tm.waiting());
    }

    @Test
    void aBundleIsAllOrNothingSoNoAgvIsLeftStandingOnTheNoStopNode() {
        ReservationTrafficManager tm = new ReservationTrafficManager(lane(), CLOCK, Duration.ofSeconds(3), 1);
        Fleet f = new Fleet(tm);
        f.park("Z", "L3"); // L2 다음 정지 가능 노드 L3 가 찼다
        f.park("Y", "L1");
        f.go("Y", "L1", "L2", "L3", "L4");
        assertEquals(1, f.granted.get("Y"), "L2 는 비었지만 L3 가 차 있어 L2 도 잡지 않는다");
        f.go("Z", "L3", "L4");
        f.move("Z");
        assertEquals(3, f.granted.get("Y"));
    }
}
