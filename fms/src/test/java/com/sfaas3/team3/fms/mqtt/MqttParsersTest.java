package com.sfaas3.team3.fms.mqtt;

import static org.junit.jupiter.api.Assertions.*;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import com.sfaas3.team3.fms.TestWorld;
import com.sfaas3.team3.fms.fleet.domain.FleetRegistry.AgvReport;
import com.sfaas3.team3.fms.fleet.domain.FleetRegistry.ConnectionState;
import com.sfaas3.team3.fms.task.domain.Plan;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class MqttParsersTest {
    static final JsonMapper JSON = JsonMapper.builder().build();

    /** T3-10 §5 의 계획 예시 그대로. */
    static final String PLAN_EXAMPLE = "{\"msg_id\":\"test-plan-1\",\"ts\":\"2026-11-16T10:00:00+09:00\","
            + "\"plan_id\":\"PLAN-261116-01\",\"version\":1,\"items\":[{\"seq\":1,\"spec\":\"CARGO\",\"qty\":6,"
            + "\"planned_start\":\"2026-11-16T10:00:00+09:00\",\"priority\":0},{\"seq\":2,\"spec\":\"PASSENGER\","
            + "\"qty\":2,\"planned_start\":null,\"priority\":0}]}";

    // ---- plan
    @Test
    void parsesTheDocumentedPlanExample() {
        Plan p = PlanParser.parse(PLAN_EXAMPLE);
        assertEquals("PLAN-261116-01", p.planId());
        assertEquals(1, p.version());
        assertEquals(2, p.items().size());
        assertEquals("CARGO", p.items().get(0).spec());
        assertEquals(6, p.items().get(0).qty());
        assertEquals(Instant.parse("2026-11-16T01:00:00Z"), p.items().get(0).plannedStart(), "+09:00 → UTC 로 환산");
        assertNull(p.items().get(1).plannedStart());
        assertEquals(0, p.items().get(1).priority());
    }

    @Test
    void missingPriorityDefaultsToZero() {
        Plan p = PlanParser.parse("{\"plan_id\":\"P\",\"version\":1,\"items\":[{\"seq\":1,\"spec\":\"CARGO\",\"qty\":1}]}");
        assertEquals(0, p.items().get(0).priority());
    }

    @Test
    void malformedPlansAreRejected() {
        for (String bad : List.of("not json", "[]", "{}", "{\"plan_id\":\"P\",\"version\":1}",
                "{\"plan_id\":\"\",\"version\":1,\"items\":[]}", "{\"plan_id\":\"P\",\"version\":\"1\",\"items\":[]}",
                "{\"plan_id\":\"P\",\"version\":1,\"items\":[{\"seq\":1,\"spec\":\"C\",\"qty\":0}]}",
                "{\"plan_id\":\"P\",\"version\":1,\"items\":[{\"seq\":1,\"spec\":\"C\",\"qty\":1},{\"seq\":1,\"spec\":\"C\",\"qty\":1}]}",
                "{\"plan_id\":\"P\",\"version\":1,\"items\":[{\"seq\":1,\"spec\":\"C\",\"qty\":1.5}]}")) {
            assertThrows(IllegalArgumentException.class, () -> PlanParser.parse(bad), bad);
        }
        assertThrows(RuntimeException.class, () -> PlanParser.parse(
                "{\"plan_id\":\"P\",\"version\":1,\"items\":[{\"seq\":1,\"spec\":\"C\",\"qty\":1,\"planned_start\":\"내일\"}]}"));
    }

    // ---- VDA state / connection
    @Test
    void parsesAVdaStateIntoAReport() {
        AgvReport r = VdaParser.parseState("AGV-B01", "{\"orderId\":\"T1\",\"lastNodeId\":\"N_BF\",\"driving\":true,"
                + "\"batteryState\":{\"batteryCharge\":63.5},\"errors\":[{\"errorType\":\"x\"}],"
                + "\"nodeStates\":[{\"nodeId\":\"J1\"}],\"edgeStates\":[],\"actionStates\":[]}");
        assertEquals("AGV-B01", r.agvId());
        assertEquals("T1", r.orderId());
        assertEquals("N_BF", r.lastNodeId());
        assertTrue(r.driving());
        assertEquals(63.5, r.batteryPct());
        assertEquals(1, r.errorCount());
        assertFalse(r.orderFinished(), "남은 노드가 있다");
    }

    @Test
    void orderIsFinishedWhenNothingRemainsAndAllActionsFinished() {
        assertTrue(VdaParser.parseState("A", "{\"orderId\":\"T1\",\"lastNodeId\":\"N\",\"nodeStates\":[],\"edgeStates\":[],"
                + "\"actionStates\":[{\"actionStatus\":\"FINISHED\"}]}").orderFinished());
        assertTrue(VdaParser.parseState("A", "{\"orderId\":\"T1\",\"lastNodeId\":\"N\"}").orderFinished(), "필드가 없으면 남은 것 없음");
        assertFalse(VdaParser.parseState("A", "{\"orderId\":\"T1\",\"nodeStates\":[],\"edgeStates\":[],"
                + "\"actionStates\":[{\"actionStatus\":\"RUNNING\"}]}").orderFinished());
        assertFalse(VdaParser.parseState("A", "{\"orderId\":\"T1\",\"edgeStates\":[{\"edgeId\":\"e\"}]}").orderFinished());
    }

    @Test
    void stateWithoutAnOrderIsNeverFinishedAndBlankValuesBecomeNull() {
        AgvReport r = VdaParser.parseState("A", "{\"orderId\":\"\",\"lastNodeId\":\"\"}");
        assertNull(r.orderId());
        assertNull(r.lastNodeId());
        assertFalse(r.orderFinished());
        assertFalse(r.driving());
        assertNull(r.batteryPct());
        assertEquals(0, r.errorCount());
    }

    @Test
    void parsesConnectionStates() {
        assertEquals(ConnectionState.ONLINE, VdaParser.parseConnection("{\"connectionState\":\"ONLINE\"}"));
        assertEquals(ConnectionState.OFFLINE, VdaParser.parseConnection("{\"connectionState\":\"OFFLINE\"}"));
        assertEquals(ConnectionState.CONNECTIONBROKEN, VdaParser.parseConnection("{\"connectionState\":\"CONNECTIONBROKEN\"}"));
        assertThrows(IllegalArgumentException.class, () -> VdaParser.parseConnection("{\"connectionState\":\"WAT\"}"));
        assertThrows(IllegalArgumentException.class, () -> VdaParser.parseConnection("{}"));
        assertThrows(IllegalArgumentException.class, () -> VdaParser.parseConnection("nope"));
        assertThrows(IllegalArgumentException.class, () -> VdaParser.parseState("A", "[1]"));
    }

    // ---- 토픽
    @Test
    void agvIdIsTakenFromTheTopic() {
        assertEquals("AGV-B01", Topics.agvIdOf("uagv/v2/ontrack/AGV-B01/state"));
        assertEquals("AGV-B01", Topics.agvIdOf(Topics.agvConnection("AGV-B01")));
        assertNull(Topics.agvIdOf("uagv/v2/other/AGV-B01/state"));
        assertNull(Topics.agvIdOf("uagv/v2/ontrack/state"));
        assertEquals("uagv/v2/ontrack/AGV-B01/order", Topics.agvOrder("AGV-B01"));
        assertEquals("uagv/v2/ontrack/AGV-B01/instantActions", Topics.agvInstantActions("AGV-B01"));
    }

    // ---- VDA order
    @Test
    void buildsAnOrderWhoseIdIsTheTaskIdAndWhoseNodesFollowThePath() throws Exception {
        VdaOrderBuilder b = VdaOrderBuilder.defaults(new TestWorld().clock);
        JsonNode o = JSON.readTree(b.build("AGV-B01", "PLAN-1-1-1-L1", List.of("P1", "J1", "N_BF")));
        assertEquals("PLAN-1-1-1-L1", o.get("orderId").asString(), "orderId = task_id");
        assertEquals("AGV-B01", o.get("serialNumber").asString());
        assertEquals("ontrack", o.get("manufacturer").asString());
        assertEquals("2.1.0", o.get("version").asString());
        assertEquals(0, o.get("orderUpdateId").asInt());
        assertEquals("2026-11-16T01:00:00.000Z", o.get("timestamp").asString());
        assertEquals(3, o.get("nodes").size());
        assertEquals(2, o.get("edges").size());
        assertEquals("P1", o.get("nodes").get(0).get("nodeId").asString());
        assertEquals(0, o.get("nodes").get(0).get("sequenceId").asInt());
        assertEquals(2, o.get("nodes").get(1).get("sequenceId").asInt());
        assertEquals(1, o.get("edges").get(0).get("sequenceId").asInt());
        assertEquals("P1", o.get("edges").get(0).get("startNodeId").asString());
        assertEquals("J1", o.get("edges").get(0).get("endNodeId").asString());
        assertEquals(3, o.get("edges").get(1).get("sequenceId").asInt());
        assertTrue(o.get("nodes").get(0).get("released").asBoolean());
        assertTrue(o.get("nodes").get(0).get("actions").isEmpty(), "액션은 interface.md 확인 전까지 비어 있다");
    }

    @Test
    void headerIdCountsPerAgvAndASingleNodePathHasNoEdges() throws Exception {
        VdaOrderBuilder b = VdaOrderBuilder.defaults(new TestWorld().clock);
        assertEquals(1, JSON.readTree(b.build("AGV-B01", "T1", List.of("A"))).get("headerId").asInt());
        assertEquals(2, JSON.readTree(b.build("AGV-B01", "T2", List.of("A", "B"))).get("headerId").asInt());
        JsonNode other = JSON.readTree(b.build("AGV-B02", "T3", List.of("A")));
        assertEquals(1, other.get("headerId").asInt());
        assertTrue(other.get("edges").isEmpty());
        assertThrows(IllegalArgumentException.class, () -> b.build("AGV-B01", "T4", List.of()));
    }
}
