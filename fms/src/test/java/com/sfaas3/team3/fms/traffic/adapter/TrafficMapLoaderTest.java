package com.sfaas3.team3.fms.traffic.adapter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sfaas3.team3.fms.traffic.domain.TrafficMap;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 기준정보 nodes·edges → TrafficMap (T3-42 2-2). */
class TrafficMapLoaderTest {

    static final Path REAL = Path.of("..", "docs", "design", "master-data");

    @TempDir
    Path tmp;

    private Path write(String nodes, String edges) throws IOException {
        Files.writeString(tmp.resolve("nodes.json"), nodes, StandardCharsets.UTF_8);
        Files.writeString(tmp.resolve("edges.json"), edges, StandardCharsets.UTF_8);
        return tmp;
    }

    private static String rows(String... rows) {
        return "{\"rows\":[" + String.join(",", rows) + "]}";
    }

    private static String node(String id, String kind) {
        return "{\"node_id\":\"" + id + "\",\"kind\":\"" + kind + "\",\"network\":\"N\"}";
    }

    private static String edge(String from, String to, String direction, String zone) {
        String z = zone == null ? "" : ",\"traffic_zone\":\"" + zone + "\"";
        return "{\"from_node\":\"" + from + "\",\"to_node\":\"" + to + "\",\"network\":\"N\",\"direction\":\""
                + direction + "\"" + z + "}";
    }

    @Test
    void theTeamMasterDataLoadsAndKeepsItsZoneAndParkNodes() {
        TrafficMap m = TrafficMapLoader.load(REAL);
        // 이 배치에서 구역이 몇 개인지·이름이 무엇인지는 기준정보가 바뀔 수 있으므로(#97) 코드에 박지 않고 구조만 본다.
        assertTrue(m.nodeIds().size() > 20);
        assertTrue(m.corridorIds().size() > 10);
        assertEquals(Set.of("INT-01"), m.zoneIds(), "지금 기준정보의 통제 구역");
        assertEquals(Integer.MAX_VALUE, m.capacity("D_WB"), "차체 AGV 대기 노드(park)는 여러 대");
        assertEquals(1, m.capacity("D_BF"));
        assertTrue(m.zonesOfNode("N_KT").contains("INT-01"));
    }

    @Test
    void zoneAndKindAreReadFromTheSheets() throws IOException {
        Path dir = write(rows(node("A", "aisle"), node("B", "aisle"), node("P", "park")),
                rows(edge("A", "B", "양방향", "Z1"), edge("B", "P", "양방향", null)));
        TrafficMap m = TrafficMapLoader.load(dir);
        assertEquals(Set.of("Z1"), m.zoneIds());
        assertEquals(java.util.Optional.of("Z1"), m.zoneOfLink("A", "B"));
        assertEquals(java.util.Optional.empty(), m.zoneOfLink("B", "P"));
        assertEquals(Integer.MAX_VALUE, m.capacity("P"));
        assertEquals(1, m.capacity("A"));
    }

    @Test
    void aBlankZoneMeansNoZone() throws IOException {
        Path dir = write(rows(node("A", "aisle"), node("B", "aisle")), rows(edge("A", "B", "양방향", "")));
        assertEquals(Set.of(), TrafficMapLoader.load(dir).zoneIds());
    }

    @Test
    void aOneWayEdgeIsAcceptedInItsDirectionOnly() throws IOException {
        // T3-109(ADR-0023): 예전에는 "단방향"을 거부했다. 새 지도는 차선이 모두 단방향이라 받는다
        Path dir = write(rows(node("A", "aisle"), node("B", "aisle")), rows(edge("A", "B", "단방향", null)));
        TrafficMap m = TrafficMapLoader.load(dir);
        assertTrue(m.hasLink("A", "B"));
        assertFalse(m.hasLink("B", "A"));
    }

    @Test
    void anUnknownDirectionIsRejectedLikeTheMasterDataLoaderDoes() throws IOException {
        Path dir = write(rows(node("A", "aisle"), node("B", "aisle")), rows(edge("A", "B", "역방향", null)));
        assertThrows(IllegalArgumentException.class, () -> TrafficMapLoader.load(dir));
    }

    @Test
    void missingOrEmptySheetsAreRejected() throws IOException {
        assertThrows(IllegalArgumentException.class, () -> TrafficMapLoader.load(tmp.resolve("nowhere")));
        Path empty = write(rows(), rows());
        assertThrows(IllegalArgumentException.class, () -> TrafficMapLoader.load(empty));
    }

    @Test
    void anEdgeToAnUnknownNodeIsRejected() throws IOException {
        Path dir = write(rows(node("A", "aisle")), rows(edge("A", "GHOST", "양방향", null)));
        assertThrows(IllegalArgumentException.class, () -> TrafficMapLoader.load(dir));
    }

    @Test
    void homeNodesMapEachAgvToTheNodeOfItsHomeStation() {
        java.util.Map<String, String> homes = TrafficMapLoader.homeNodes(java.nio.file.Path.of("..", "docs", "design", "master-data"));
        org.junit.jupiter.api.Assertions.assertEquals("D_WB", homes.get("AGV-B01"));
        // T3-96(#134): AGV마다 대기 자리가 따로 있다(차체 B1~B4, 부품 P1·P2)
        org.junit.jupiter.api.Assertions.assertEquals("D_WB2", homes.get("AGV-B02"));
        org.junit.jupiter.api.Assertions.assertEquals("D_WB3", homes.get("AGV-B03"));
        org.junit.jupiter.api.Assertions.assertEquals("D_WB4", homes.get("AGV-B04"));
        org.junit.jupiter.api.Assertions.assertEquals("D_WP1", homes.get("AGV-P01"));
        org.junit.jupiter.api.Assertions.assertEquals("D_WP2", homes.get("AGV-P02"));
    }
}
