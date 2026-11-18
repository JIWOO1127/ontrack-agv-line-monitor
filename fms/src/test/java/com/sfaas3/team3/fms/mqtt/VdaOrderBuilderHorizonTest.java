package com.sfaas3.team3.fms.mqtt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sfaas3.team3.fms.common.JsonSupport;
import com.sfaas3.team3.fms.mqtt.VdaOrderBuilder.NodeAction;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** horizon(released=false)·HARD 액션·suffix update (T3-42, interface.md §3.9 규칙 6). */
class VdaOrderBuilderHorizonTest {

    private static final List<String> PATH = List.of("N0", "N1", "N2", "N3", "N4");

    private final VdaOrderBuilder builder =
            new VdaOrderBuilder(Clock.fixed(Instant.parse("2026-11-19T00:00:00Z"), ZoneOffset.UTC), "2.1.0", "ontrack");

    private static JsonNode json(String s) {
        return JsonSupport.readObject(s);
    }

    private static List<NodeAction> actions() {
        return List.of(
                NodeAction.pick(1, "T-1-pick", "PV5-261119-0001", "BODY"),
                NodeAction.drop(4, "T-1-drop", "PV5-261119-0001", "BODY"));
    }

    // ---------------------------------------------------------------- 기존 모양은 그대로

    @Test
    void theOldBuildStillSendsEverythingReleasedWithoutActions() {
        JsonNode o = json(builder.build("AGV-B01", "T-1", PATH, 0));
        for (JsonNode n : o.get("nodes")) {
            assertTrue(n.get("released").asBoolean());
            assertEquals(0, n.get("actions").size());
        }
        for (JsonNode e : o.get("edges")) {
            assertTrue(e.get("released").asBoolean());
        }
        assertEquals(5, o.get("nodes").size());
        assertEquals(4, o.get("edges").size());
    }

    // ---------------------------------------------------------------- 첫 order: base + horizon

    @Test
    void firstOrderReleasesOnlyTheGrantedPrefixAndLeavesTheRestAsHorizon() {
        JsonNode o = json(builder.build("AGV-B01", "T-1", PATH, 0, 2, actions()));
        assertEquals("T-1", o.get("orderId").asString());
        assertEquals(0, o.get("orderUpdateId").asInt());
        JsonNode nodes = o.get("nodes");
        JsonNode edges = o.get("edges");
        assertEquals(5, nodes.size());
        assertEquals(4, edges.size());
        boolean[] nodeReleased = {true, true, false, false, false};
        boolean[] edgeReleased = {true, false, false, false};
        for (int i = 0; i < 5; i++) {
            assertEquals(2 * i, nodes.get(i).get("sequenceId").asInt());
            assertEquals(nodeReleased[i], nodes.get(i).get("released").asBoolean(), "노드 " + i);
        }
        for (int i = 0; i < 4; i++) {
            assertEquals(2 * i + 1, edges.get(i).get("sequenceId").asInt());
            assertEquals(edgeReleased[i], edges.get(i).get("released").asBoolean(), "간선 " + i);
            assertEquals(edges.get(i).get("released").asBoolean(), nodes.get(i + 1).get("released").asBoolean(),
                    "간선과 도착 노드의 released 는 같아야 한다");
        }
    }

    @Test
    void hardPickAndDropActionsAreAttachedToTheirNodes() {
        JsonNode nodes = json(builder.build("AGV-B01", "T-1", PATH, 0, 2, actions())).get("nodes");
        assertEquals(0, nodes.get(0).get("actions").size());
        JsonNode pick = nodes.get(1).get("actions").get(0);
        assertEquals("T-1-pick", pick.get("actionId").asString());
        assertEquals("pick", pick.get("actionType").asString());
        assertEquals("HARD", pick.get("blockingType").asString());
        assertEquals("loadId", pick.get("actionParameters").get(0).get("key").asString());
        assertEquals("PV5-261119-0001", pick.get("actionParameters").get(0).get("value").asString());
        assertEquals("loadType", pick.get("actionParameters").get(1).get("key").asString());
        assertEquals("BODY", pick.get("actionParameters").get(1).get("value").asString());
        JsonNode drop = nodes.get(4).get("actions").get(0);
        assertEquals("drop", drop.get("actionType").asString());
        assertEquals("T-1-drop", drop.get("actionId").asString());
    }

    @Test
    void aFullyReleasedPathIsAllowed() {
        JsonNode o = json(builder.build("AGV-B01", "T-1", PATH, 0, 5, actions()));
        for (JsonNode n : o.get("nodes")) {
            assertTrue(n.get("released").asBoolean());
        }
    }

    // ---------------------------------------------------------------- 갱신: 앵커부터의 suffix

    @Test
    void anUpdateStartsAtTheLastReleasedNodeAndKeepsItsSequenceAndActions() {
        // 처음에 2개 확정(앵커 = 인덱스 1, 픽업 액션이 붙은 노드). 이제 4개 확정.
        JsonNode u = json(builder.update("AGV-B01", "T-1", PATH, 1, 1, 4, actions()));
        assertEquals("T-1", u.get("orderId").asString());
        assertEquals(1, u.get("orderUpdateId").asInt());
        JsonNode nodes = u.get("nodes");
        JsonNode edges = u.get("edges");
        assertEquals(4, nodes.size(), "앵커(1)부터 끝(4)까지");
        assertEquals(3, edges.size());
        assertEquals("N1", nodes.get(0).get("nodeId").asString());
        assertEquals(2, nodes.get(0).get("sequenceId").asInt(), "앵커의 sequenceId 는 그대로");
        assertTrue(nodes.get(0).get("released").asBoolean());
        assertEquals("T-1-pick", nodes.get(0).get("actions").get(0).get("actionId").asString(), "앵커의 액션은 그대로 복사");
        boolean[] nodeReleased = {true, true, true, false};
        boolean[] edgeReleased = {true, true, false};
        for (int i = 0; i < 4; i++) {
            assertEquals(2 * (1 + i), nodes.get(i).get("sequenceId").asInt());
            assertEquals(nodeReleased[i], nodes.get(i).get("released").asBoolean(), "노드 " + (1 + i));
        }
        for (int i = 0; i < 3; i++) {
            assertEquals(2 * (1 + i) + 1, edges.get(i).get("sequenceId").asInt());
            assertEquals(edgeReleased[i], edges.get(i).get("released").asBoolean(), "간선 " + (1 + i));
            assertEquals("N" + (1 + i), edges.get(i).get("startNodeId").asString());
        }
    }

    @Test
    void anUpdateThatReleasesTheWholeRestHasNoHorizonLeft() {
        JsonNode u = json(builder.update("AGV-B01", "T-1", PATH, 2, 3, 5, actions()));
        for (JsonNode n : u.get("nodes")) {
            assertTrue(n.get("released").asBoolean());
        }
        assertEquals("T-1-drop", u.get("nodes").get(1).get("actions").get(0).get("actionId").asString());
    }

    @Test
    void headerIdKeepsCountingPerAgvAcrossOrdersAndUpdates() {
        long first = json(builder.build("AGV-B01", "T-1", PATH, 0, 2, actions())).get("headerId").asLong();
        long second = json(builder.update("AGV-B01", "T-1", PATH, 1, 1, 4, actions())).get("headerId").asLong();
        long other = json(builder.build("AGV-B02", "T-2", PATH, 0, 2, actions())).get("headerId").asLong();
        assertEquals(1, first);
        assertEquals(2, second);
        assertEquals(1, other);
    }

    // ---------------------------------------------------------------- 잘못된 입력

    @Test
    void invalidArgumentsAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> builder.build("A", "T", List.of(), 0, 1, List.of()));
        assertThrows(IllegalArgumentException.class, () -> builder.build("A", "T", PATH, 0, 0, List.of()), "확정 0개");
        assertThrows(IllegalArgumentException.class, () -> builder.build("A", "T", PATH, 0, 6, List.of()), "확정이 경로보다 많음");
        assertThrows(IllegalArgumentException.class, () -> builder.build("A", "T", PATH, 0, 2, null));
        assertThrows(IllegalArgumentException.class,
                () -> builder.build("A", "T", PATH, 0, 2, List.of(NodeAction.pick(9, "a", "L", "BODY"))), "없는 노드의 액션");
        assertThrows(IllegalArgumentException.class,
                () -> builder.update("A", "T", PATH, 1, 2, 2, List.of()), "앵커는 확정 범위의 마지막 노드보다 앞이어야 한다");
        assertThrows(IllegalArgumentException.class, () -> builder.update("A", "T", PATH, 1, -1, 2, List.of()));
        assertThrows(IllegalArgumentException.class, () -> builder.update("A", "T", PATH, 1, 1, 9, List.of()));
        assertThrows(IllegalArgumentException.class, () -> NodeAction.pick(0, " ", "L", "BODY"));
        assertThrows(IllegalArgumentException.class, () -> NodeAction.pick(0, "a", null, "BODY"));
        assertThrows(IllegalArgumentException.class, () -> NodeAction.pick(-1, "a", "L", "BODY"));
    }

    @Test
    void anInvalidCallDoesNotConsumeAHeaderId() {
        assertThrows(IllegalArgumentException.class, () -> builder.build("A", "T", PATH, 0, 0, List.of()));
        assertEquals(1, json(builder.build("A", "T", PATH, 0, 2, List.of())).get("headerId").asLong());
        assertFalse(false);
    }
}
