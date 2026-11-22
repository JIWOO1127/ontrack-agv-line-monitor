package com.sfaas3.team3.fms.traffic.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sfaas3.team3.fms.traffic.domain.TrafficMap.LinkSpec;
import com.sfaas3.team3.fms.traffic.domain.TrafficMap.NodeSpec;
import com.sfaas3.team3.fms.traffic.domain.TrafficMap.Step;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

class TrafficMapTest {

    private static List<NodeSpec> nodes(String kind, String... ids) {
        List<NodeSpec> out = new ArrayList<>();
        for (String id : ids) {
            out.add(new NodeSpec(id, kind));
        }
        return out;
    }

    private static LinkSpec link(String a, String b) {
        return new LinkSpec(a, b, "N", null, true);
    }

    private static TrafficMap map(List<NodeSpec> nodes, LinkSpec... links) {
        return TrafficMap.of(nodes, List.of(links), TrafficMap.DEFAULT_MULTI_OCCUPANCY_KINDS);
    }

    // ---------------------------------------------------------------- 구간(corridor) 도출

    @Test
    void aStraightChainIsOneCorridorWithBothEndsAsBoundaries() {
        TrafficMap m = map(nodes("aisle", "A", "B", "C", "D"), link("A", "B"), link("B", "C"), link("C", "D"));
        assertEquals(Set.of("A>B>C>D"), m.corridorIds());
        assertEquals(List.of("A", "B", "C", "D"), m.corridorNodes("A>B>C>D"));
        assertTrue(m.isBoundary("A"));
        assertTrue(m.isBoundary("D"));
        assertFalse(m.isBoundary("B"));
        assertFalse(m.isBoundary("C"));
    }

    @Test
    void directionIsRelativeToTheCorridorAndSameForBothInputOrientations() {
        TrafficMap m = map(nodes("aisle", "A", "B", "C"), link("B", "A"), link("C", "B"));
        assertEquals(Optional.of(new Step("A>B>C", "F")), m.stepOf("A", "B"));
        assertEquals(Optional.of(new Step("A>B>C", "F")), m.stepOf("B", "C"));
        assertEquals(Optional.of(new Step("A>B>C", "B")), m.stepOf("C", "B"));
        assertEquals(Optional.of(new Step("A>B>C", "B")), m.stepOf("B", "A"));
    }

    @Test
    void aBranchNodeSplitsCorridors() {
        // 차체 선로 모양: V0 - V1 - V2 에 도킹 D1 이 V1 에서 갈라진다.
        TrafficMap m = map(nodes("aisle", "V0", "V1", "V2", "D1"),
                link("V0", "V1"), link("V1", "V2"), link("V1", "D1"));
        assertTrue(m.isBoundary("V1"));
        assertEquals(3, m.corridorIds().size());
        assertEquals(Optional.of("V0>V1"), m.stepOf("V0", "V1").map(Step::corridorId));
        assertEquals(Optional.of("D1>V1"), m.stepOf("V1", "D1").map(Step::corridorId));
    }

    @Test
    void aParkNodeIsAlwaysABoundaryEvenWithTwoNeighbours() {
        List<NodeSpec> all = new ArrayList<>(nodes("aisle", "A", "C"));
        all.add(new NodeSpec("P", "park"));
        TrafficMap withPark = map(all, link("A", "P"), link("P", "C"));
        assertTrue(withPark.isBoundary("P"));
        assertEquals(2, withPark.corridorIds().size());
        // 같은 모양이라도 park 가 아니면 한 구간이다
        List<NodeSpec> plain = new ArrayList<>(nodes("aisle", "A", "C"));
        plain.add(new NodeSpec("P", "aisle"));
        assertEquals(1, map(plain, link("A", "P"), link("P", "C")).corridorIds().size());
    }

    @Test
    void aRingWithoutBoundariesStillGetsOneCorridorWithoutLooping() {
        TrafficMap m = map(nodes("aisle", "A", "B", "C"), link("A", "B"), link("B", "C"), link("C", "A"));
        assertEquals(1, m.corridorIds().size());
        assertTrue(m.stepOf("A", "B").isPresent());
        assertTrue(m.stepOf("C", "A").isPresent());
    }

    @Test
    void resultDoesNotDependOnInputOrder() {
        List<NodeSpec> n = nodes("aisle", "A", "B", "C", "D", "E");
        LinkSpec[] links = {link("A", "B"), link("B", "C"), link("C", "D"), link("C", "E")};
        TrafficMap forward = map(n, links);
        List<NodeSpec> reversedNodes = new ArrayList<>(n);
        Collections.reverse(reversedNodes);
        LinkSpec[] reversedLinks = {link("E", "C"), link("D", "C"), link("C", "B"), link("B", "A")};
        TrafficMap backward = map(reversedNodes, reversedLinks);
        assertEquals(forward.corridorIds(), backward.corridorIds());
        assertEquals(forward.stepOf("A", "B"), backward.stepOf("A", "B"));
        assertEquals(forward.stepOf("C", "E"), backward.stepOf("C", "E"));
    }

    // ---------------------------------------------------------------- 노드 용량: 가정을 못박는다

    @Test
    void capacityComesFromNodeKindParkIsMultiEverythingElseIsOne() {
        // 가정(docs 와 TrafficMap 에 적힘): 여러 대가 함께 있을 수 있는 것은 kind 가 park 인 노드뿐이다.
        List<NodeSpec> n = List.of(new NodeSpec("HOME", "park"), new NodeSpec("X", "aisle"), new NodeSpec("D", "dock"),
                new NodeSpec("C", "charge"));
        TrafficMap m = map(n, link("HOME", "X"), link("X", "D"), link("X", "C"));
        assertEquals(Integer.MAX_VALUE, m.capacity("HOME"));
        assertEquals(1, m.capacity("X"));
        assertEquals(1, m.capacity("D"));
        assertEquals(1, m.capacity("C"), "충전 노드는 한 대(가정)");
    }

    @Test
    void theMultiOccupancyKindsAreConfigurable() {
        List<NodeSpec> n = List.of(new NodeSpec("C", "charge"), new NodeSpec("X", "aisle"));
        TrafficMap m = TrafficMap.of(n, List.of(link("C", "X")), Set.of("charge"));
        assertEquals(Integer.MAX_VALUE, m.capacity("C"));
        assertEquals(1, m.capacity("X"));
    }

    // ---------------------------------------------------------------- 통제 구역

    @Test
    void zoneNodeMeansTheZonePassesThroughIt() {
        // 가운데 노드(Z 간선 두 개)와 막다른 도킹(모든 간선이 Z)은 구역 안, 한쪽만 Z 인 입구는 구역 밖.
        List<NodeSpec> n = nodes("aisle", "GATE", "MID", "DOCK", "OUT");
        TrafficMap m = TrafficMap.of(n, List.of(
                new LinkSpec("OUT", "GATE", "N", null, true),
                new LinkSpec("GATE", "MID", "N", "Z", true),
                new LinkSpec("MID", "DOCK", "N", "Z", true),
                new LinkSpec("MID", "OUT", "N", null, true)), Set.of("park"));
        assertEquals(Set.of(), m.zonesOfNode("GATE"));
        assertEquals(Set.of("Z"), m.zonesOfNode("MID"));
        assertEquals(Set.of("Z"), m.zonesOfNode("DOCK"));
        assertEquals(Optional.of("Z"), m.zoneOfLink("GATE", "MID"));
        assertEquals(Optional.empty(), m.zoneOfLink("OUT", "GATE"));
        assertEquals(Set.of("Z"), m.zoneIds());
    }

    @Test
    void aNodeWhereTheZoneChangesIsABoundary() {
        // OUT-GATE-MID: GATE 는 차수 2 이지만 한쪽만 구역이라 구간을 끊는다
        TrafficMap m = TrafficMap.of(nodes("aisle", "OUT", "GATE", "MID", "X"), List.of(
                new LinkSpec("OUT", "GATE", "N", null, true),
                new LinkSpec("GATE", "MID", "N", "Z", true),
                new LinkSpec("MID", "X", "N", null, true)), Set.of("park"));
        assertTrue(m.isBoundary("GATE"));
    }

    @Test
    void mainLayoutHasOnePointIntersection() {
        TrafficMap m = TrafficFixtures.mainParts().map();
        assertEquals(Set.of(TrafficFixtures.ZONE), m.zoneIds());
        assertEquals(Set.of(TrafficFixtures.ZONE), m.zonesOfNode("N_KT"));
        assertEquals(Set.of(TrafficFixtures.ZONE), m.zonesOfNode("D_KT"));
        assertEquals(Set.of(), m.zonesOfNode("N_P2"), "입구 노드는 구역 밖");
        assertEquals(Optional.of(TrafficFixtures.ZONE), m.zoneOfLink("N_P2", "N_KT"));
        assertEquals(Optional.of(TrafficFixtures.ZONE), m.zoneOfLink("N_KT", "D_KT"));
        assertEquals(Optional.empty(), m.zoneOfLink("N_KT", "N_CH1"));
    }

    @Test
    void layout97HasAThreeNodeZone() {
        TrafficMap m = TrafficFixtures.layout97Parts().map();
        assertEquals(Set.of(TrafficFixtures.ZONE), m.zoneIds());
        assertEquals(Set.of(TrafficFixtures.ZONE), m.zonesOfNode("N_KT"));
        assertEquals(Set.of(TrafficFixtures.ZONE), m.zonesOfNode("D_KT"));
        assertEquals(Set.of(), m.zonesOfNode("N_KT_W"), "서쪽 입구는 구역 밖");
        assertEquals(Set.of(), m.zonesOfNode("N_KT_E"), "동쪽 입구는 구역 밖");
        assertEquals(Optional.of(TrafficFixtures.ZONE), m.zoneOfLink("N_KT_W", "N_KT"));
        assertEquals(Optional.of(TrafficFixtures.ZONE), m.zoneOfLink("N_KT", "N_KT_E"));
        assertTrue(m.isBoundary("N_KT_W"), "구역이 바뀌는 노드는 구간 경계");
    }

    // ---------------------------------------------------------------- 실제 배치

    @Test
    void bodyChainHasNoZonesAndEverySegmentBetweenJunctionsIsItsOwnCorridor() {
        TrafficFixtures.Layout body = TrafficFixtures.bodyChain();
        TrafficMap m = body.map();
        assertEquals(Set.of(), m.zoneIds());
        assertEquals(body.links().size(), m.corridorIds().size(), "모든 노드가 분기·막다른 곳이라 간선마다 한 구간");
        assertEquals(Integer.MAX_VALUE, m.capacity("D_WB"));
        assertEquals(1, m.capacity("V_BF"));
    }

    @Test
    void mainPartsHasAnInteriorChainOfNodesInOneCorridor() {
        TrafficMap m = TrafficFixtures.mainParts().map();
        Step s = m.stepOf("N_WH", "N_W1").orElseThrow();
        assertEquals(List.of("N_WH", "N_W1", "N_W2", "P_S1"), m.corridorNodes(s.corridorId()));
        assertEquals("F", s.direction());
        assertEquals(s.corridorId(), m.stepOf("N_W1", "N_W2").orElseThrow().corridorId());
        assertEquals("B", m.stepOf("N_W2", "N_W1").orElseThrow().direction());
    }

    // ---------------------------------------------------------------- 잘못된 입력

    @Test
    void unknownNodesAndLinksAreReportedAsAbsentNotGuessed() {
        TrafficMap m = map(nodes("aisle", "A", "B"), link("A", "B"));
        assertFalse(m.hasNode("Z"));
        assertFalse(m.hasNode(null));
        assertFalse(m.hasLink("A", "Z"));
        assertFalse(m.hasLink(null, "A"));
        assertEquals(Optional.empty(), m.stepOf("A", "Z"));
        assertEquals(Optional.empty(), m.stepOf(null, "A"));
        assertThrows(IllegalArgumentException.class, () -> m.capacity("Z"));
    }

    @Test
    void invalidDefinitionsAreRejected() {
        List<NodeSpec> n = nodes("aisle", "A", "B");
        // T3-109: 단방향은 받는다(아래 단방향 절). 대신 같은 두 노드를 단방향과 양방향으로, 또는 서로 반대 단방향 두 개로 적으면 거부한다
        assertThrows(IllegalArgumentException.class,
                () -> TrafficMap.of(n, List.of(link("A", "B"), oneWay("A", "B")), Set.of("park")),
                "같은 두 노드에 단방향과 양방향");
        assertThrows(IllegalArgumentException.class,
                () -> TrafficMap.of(n, List.of(oneWay("A", "B"), oneWay("B", "A")), Set.of("park")),
                "서로 반대인 단방향 두 개(양방향으로 적어야 구간 방향 잠금이 걸린다)");
        assertThrows(IllegalArgumentException.class,
                () -> TrafficMap.of(n, List.of(link("A", "Z")), Set.of("park")), "없는 노드를 잇는 간선");
        assertThrows(IllegalArgumentException.class,
                () -> TrafficMap.of(n, List.of(link("A", "A")), Set.of("park")), "자기 자신을 잇는 간선");
        assertThrows(IllegalArgumentException.class,
                () -> TrafficMap.of(List.of(new NodeSpec("A", "aisle"), new NodeSpec("A", "dock")), List.of(), Set.of()),
                "같은 노드가 다른 종류로 두 번");
        assertThrows(IllegalArgumentException.class, () -> new NodeSpec(" ", "aisle"));
        assertThrows(IllegalArgumentException.class, () -> new LinkSpec(null, "B", "N", null, true));
        assertThrows(IllegalArgumentException.class, () -> TrafficMap.of(null, List.of(), Set.of()));
        assertThrows(IllegalArgumentException.class, () -> TrafficMap.of(n, null, Set.of()));
    }

    @Test
    void sameLinkListedTwiceIsOneLink() {
        TrafficMap m = map(nodes("aisle", "A", "B"), link("A", "B"), link("B", "A"));
        assertEquals(1, m.corridorIds().size());
    }

    // ---------------------------------------------------------------- 단방향(T3-109, ADR-0023)

    private static LinkSpec oneWay(String from, String to) {
        return new LinkSpec(from, to, "N", null, false);
    }

    private static LinkSpec oneWay(String from, String to, String zone) {
        return new LinkSpec(from, to, "N", zone, false);
    }

    /**
     * 작은 단방향 순환로. A→B→C→D→E→F→A 한 바퀴, B 에서 G 로 갈라져 E 로 합류(B→G→E),
     * 도크 K 는 C 에 붙은 양방향 곁가지. 구역 Z 는 B→C, C→D, C↔K(새 지도의 INT-01 모양).
     */
    private static TrafficMap loop() {
        List<NodeSpec> n = new ArrayList<>(nodes("aisle", "A", "B", "C", "D", "E", "F", "G"));
        n.addAll(nodes("dock", "K"));
        return map(n, oneWay("A", "B"), oneWay("B", "C", "Z"), oneWay("C", "D", "Z"), oneWay("D", "E"),
                oneWay("E", "F"), oneWay("F", "A"), oneWay("B", "G"), oneWay("G", "E"),
                new LinkSpec("C", "K", "N", "Z", true));
    }

    @Test
    void aOneWayLinkExistsOnlyInItsDirection() {
        TrafficMap m = loop();
        assertTrue(m.hasLink("A", "B"));
        assertFalse(m.hasLink("B", "A"), "단방향은 거꾸로 갈 수 없다");
        assertTrue(m.hasLink("C", "K"));
        assertTrue(m.hasLink("K", "C"), "양방향 곁가지는 두 방향 모두");
    }

    @Test
    void aOneWayStepIsItsOwnForwardOnlyCorridorAndHasNoTrunk() {
        TrafficMap m = loop();
        assertEquals(Optional.of(new Step("O:A>B", "F")), m.stepOf("A", "B"));
        assertEquals(Optional.of(new Step("O:C>D", "F")), m.stepOf("C", "D"));
        assertEquals(Optional.empty(), m.stepOf("B", "A"));
        assertEquals(Optional.empty(), m.trunkStepOf("A", "B"));
        // 구간(corridor) 도출은 양방향 링크만 본다: 곁가지 하나만 구간이다
        assertEquals(Set.of("C>K"), m.corridorIds());
        assertEquals(Optional.of(new Step("C>K", "F")), m.stepOf("C", "K"));
        assertEquals(Optional.of(new Step("C>K", "B")), m.stepOf("K", "C"));
    }

    @Test
    void noStopNodesAreBranchesMergesAndSpurEntrancesOnOneWayLinks() {
        TrafficMap m = loop();
        assertTrue(m.isNoStop("B"), "갈림(나가는 길 C·G)");
        assertTrue(m.isNoStop("E"), "합류(들어오는 길 D·G)");
        assertTrue(m.isNoStop("C"), "곁가지 입구(들어오는 길 B·K, 나가는 길 D·K)");
        assertFalse(m.isNoStop("A"), "평범한 차선 노드");
        assertFalse(m.isNoStop("D"), "평범한 차선 노드");
        assertFalse(m.isNoStop("G"), "평범한 차선 노드");
        assertFalse(m.isNoStop("K"), "도크(단방향 링크가 닿지 않는다)");
        assertFalse(m.isNoStop("Z"), "모르는 노드");
        assertFalse(m.isNoStop(null));
    }

    @Test
    void zonesCountOneWayLinksToo() {
        TrafficMap m = loop();
        assertEquals(Set.of("Z"), m.zonesOfNode("C"), "구역 링크 셋(B→C, C→D, C↔K)이 닿아 안");
        assertEquals(Set.of("Z"), m.zonesOfNode("K"), "막다른 곳, 닿은 링크가 모두 구역");
        assertEquals(Set.of(), m.zonesOfNode("B"), "입구(구역 링크 하나) 는 구역 밖");
        assertEquals(Set.of(), m.zonesOfNode("D"), "출구(구역 링크 하나) 는 구역 밖");
        assertEquals(Optional.of("Z"), m.zoneOfLink("C", "D"));
        assertEquals(Optional.empty(), m.zoneOfLink("D", "C"), "없는 방향의 링크는 구역도 없다");
    }

    @Test
    void theSameOneWayLinkListedTwiceIsOneLink() {
        TrafficMap m = map(nodes("aisle", "A", "B", "C"), oneWay("A", "B"), oneWay("A", "B"), oneWay("B", "C"));
        assertFalse(m.isNoStop("A"));
        assertFalse(m.isNoStop("B"));
    }

    @Test
    void oldAllBidirectionalLayoutsHaveNoNoStopNodes() {
        for (TrafficFixtures.Layout layout : List.of(TrafficFixtures.bodyChain(), TrafficFixtures.mainParts(),
                TrafficFixtures.layout97Parts())) {
            TrafficMap m = layout.map();
            for (String id : m.nodeIds()) {
                assertFalse(m.isNoStop(id), "옛 지도(전부 양방향)에서는 정지 금지 노드가 없다: " + id);
            }
        }
    }
}
