package com.sfaas3.team3.fms.mqtt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sfaas3.team3.fms.TestWorld;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** `fms/task` 의 `eta_s` 와 스테이션 ID 변환(interface.md §3.7). */
class EtaAndStationIdTest {
    static final JsonMapper JSON = JsonMapper.builder().build();

    TestWorld w;
    InMemoryMessageBus bus;

    @BeforeEach
    void setUp() {
        w = new TestWorld();
        bus = new InMemoryMessageBus();
    }

    void start(FmsMessages messages) {
        new FmsMqttHandler(bus, w.board, w.fleet, w.dispatcher, VdaOrderBuilder.defaults(w.clock), messages,
                w.cells()).start();
        bus.publish(Topics.PLAN_RELEASED, FmsMqttHandlerTest.ONE_CAR_PLAN);
        bus.publish(Topics.agvState("AGV-B01"), "{\"orderId\":\"\",\"lastNodeId\":\"P1\",\"driving\":false,"
                + "\"batteryState\":{\"batteryCharge\":80.0},\"errors\":[],\"nodeStates\":[],\"edgeStates\":[],"
                + "\"actionStates\":[]}");
        bus.publish(Topics.VEHICLE_EVENT, InboundMessagesTest.registered("PV5-261116-0001", "PLAN-1", 1));
        bus.publish(Topics.VEHICLE_EVENT,
                InboundMessagesTest.step(UUID.randomUUID().toString(), "PV5-261116-0001", "BF", "ARRIVE", null));
    }

    /** BF → 셀 task(leg 1)의 가장 최근 메시지. */
    JsonNode lastTask() throws Exception {
        JsonNode last = null;
        for (String p : bus.publishedTo(Topics.FMS_TASK)) {
            JsonNode n = JSON.readTree(p);
            if (n.get("task_id").asString().endsWith("-L1")) {
                last = n;
            }
        }
        return last;
    }

    @Test
    void assignedTaskCarriesRemainingWorkTimeInSeconds() throws Exception {
        start(new FmsMessages(w.clock));
        JsonNode t = lastTask();
        assertEquals("ASSIGNED", t.get("status").asString());
        // 빈 차 7 m ÷ 1.2 + 적재 20 m ÷ 1.0 = 25.83 → 26
        assertEquals(26, t.get("eta_s").asInt());
    }

    @Test
    void zoneIdsAreConvertedToStationIds() throws Exception {
        start(new FmsMessages(w.clock, k -> "ST-" + k, 1.2, 1.0));
        JsonNode t = lastTask();
        assertEquals("ST-BF", t.get("from_station").asString());
        assertTrue(t.get("to_station").asString().startsWith("ST-S"), t.get("to_station").asString());
        assertEquals("BF", t.get("source").asString(), "도메인 값은 그대로");
    }

    @Test
    void taskAndAssignmentTimestampsUseKstOffsetWhileVdaOrderStaysUtc() throws Exception {
        start(new FmsMessages(w.clock));
        String kst = "\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}\\.\\d{3}\\+09:00";
        assertTrue(lastTask().get("ts").asString().matches(kst), lastTask().get("ts").asString());
        JsonNode assignment = JSON.readTree(bus.publishedTo(Topics.FMS_ASSIGNMENT).get(0));
        assertTrue(assignment.get("ts").asString().matches(kst), assignment.get("ts").asString());
        // 시계 01:00Z → 한국 시간 10:00
        assertTrue(assignment.get("ts").asString().startsWith("2026-11-16T10:"), assignment.get("ts").asString());
        JsonNode order = JSON.readTree(bus.publishedTo(Topics.agvOrder("AGV-B01")).get(0));
        assertTrue(order.get("timestamp").asString().endsWith("Z"), "VDA order 는 UTC 유지");
    }

    @Test
    void plannedTaskHasNoEta() throws Exception {
        bus.publish(Topics.PLAN_RELEASED, FmsMqttHandlerTest.ONE_CAR_PLAN);
        new FmsMqttHandler(bus, w.board, w.fleet, w.dispatcher, VdaOrderBuilder.defaults(w.clock),
                new FmsMessages(w.clock), w.cells()).start();
        bus.publish(Topics.PLAN_RELEASED, FmsMqttHandlerTest.ONE_CAR_PLAN.replace("PLAN-1", "PLAN-2"));
        assertTrue(lastTask().get("eta_s").isNull());
    }

    String state(String orderId, String node, boolean driving) {
        return "{\"orderId\":\"" + orderId + "\",\"lastNodeId\":\"" + node + "\",\"driving\":" + driving
                + ",\"batteryState\":{\"batteryCharge\":80.0},\"errors\":[],\"nodeStates\":[{}],"
                + "\"edgeStates\":[{}],\"actionStates\":[]}";
    }

    @Test
    void etaFollowsTheAgvAndRepublishesOnlyOnStatusChangeOrBigChange() throws Exception {
        start(new FmsMessages(w.clock));
        String taskId = lastTask().get("task_id").asString();
        String agvState = Topics.agvState("AGV-B01");

        bus.publish(agvState, state(taskId, "P1", true)); // 출발 → TO_PICKUP, 아직 26
        assertEquals("TO_PICKUP", lastTask().get("status").asString());
        assertEquals(26, lastTask().get("eta_s").asInt());

        int before = bus.publishedTo(Topics.FMS_TASK).size();
        bus.publish(agvState, state(taskId, "J1", true)); // 24: 5 초 미만 차이라 다시 내보내지 않는다
        assertEquals(before, bus.publishedTo(Topics.FMS_TASK).size());

        bus.publish(agvState, state(taskId, "N_BF", false)); // 출발지 정지 → LOADING, 운반 구간만 남음
        assertEquals("LOADING", lastTask().get("status").asString());
        assertEquals(20, lastTask().get("eta_s").asInt());
    }

    /** 같은 task_id 로 내보낸 revision 들(내보낸 순서). */
    java.util.List<Long> revisionsOf(String taskId) throws Exception {
        java.util.List<Long> out = new java.util.ArrayList<>();
        for (String p : bus.publishedTo(Topics.FMS_TASK)) {
            JsonNode n = JSON.readTree(p);
            if (n.get("task_id").asString().equals(taskId)) {
                assertTrue(n.hasNonNull("revision"), "모든 fms/task 에 revision 이 있어야 한다: " + p);
                out.add(n.get("revision").asLong());
            }
        }
        return out;
    }

    void assertStrictlyIncreasing(java.util.List<Long> revs) {
        for (int i = 1; i < revs.size(); i++) {
            assertTrue(revs.get(i) > revs.get(i - 1), "revision 은 항상 올라야 한다: " + revs);
        }
    }

    @Test
    void everyTaskMessageCarriesRevisionAndItOnlyGoesUp() throws Exception {
        start(new FmsMessages(w.clock));
        String taskId = lastTask().get("task_id").asString();
        String agvState = Topics.agvState("AGV-B01");
        bus.publish(agvState, state(taskId, "P1", true));
        bus.publish(agvState, state(taskId, "N_BF", false));
        for (String id : java.util.List.of(taskId, "PLAN-1-1-1-L2")) {
            java.util.List<Long> revs = revisionsOf(id);
            assertTrue(revs.size() >= 2, id + " " + revs);
            assertEquals(2L, revs.get(0), "최초 PLANNED 발행: 시작 1 + 생성 기록 1");
            assertStrictlyIncreasing(revs);
        }
    }

    @Test
    void republishingWithTheSameStatusStillRaisesRevision() throws Exception {
        start(new FmsMessages(w.clock));
        // L2 는 차 연결(VEHICLE_LINKED)로 PLANNED 인 채 한 번 더 나간다: 같은 상태가 이어져도 revision 은 오른다
        String id = "PLAN-1-1-1-L2";
        java.util.List<String> statuses = new java.util.ArrayList<>();
        for (String p : bus.publishedTo(Topics.FMS_TASK)) {
            JsonNode n = JSON.readTree(p);
            if (n.get("task_id").asString().equals(id)) {
                statuses.add(n.get("status").asString());
            }
        }
        assertTrue(statuses.size() >= 2 && statuses.get(0).equals(statuses.get(1)), statuses.toString());
        assertStrictlyIncreasing(revisionsOf(id));
    }

    @Test
    void etaOnlyRepublishRaisesRevisionSoOnTrackKeepsIt() throws Exception {
        start(new FmsMessages(w.clock, k -> k, 0.5, 1.0)); // 빈 차가 느려 노드 하나로도 5초 넘게 줄어든다
        String taskId = lastTask().get("task_id").asString();
        String agvState = Topics.agvState("AGV-B01");
        bus.publish(agvState, state(taskId, "P1", true)); // TO_PICKUP, eta 34
        int before = revisionsOf(taskId).size();
        int eta0 = lastTask().get("eta_s").asInt();
        bus.publish(agvState, state(taskId, "J1", true)); // 같은 상태, eta 28
        java.util.List<Long> revs = revisionsOf(taskId);
        assertEquals(before + 1, revs.size(), "eta 가 5초 넘게 달라져 다시 내보낸다");
        assertEquals("TO_PICKUP", lastTask().get("status").asString());
        assertTrue(lastTask().get("eta_s").asInt() <= eta0 - 5);
        assertStrictlyIncreasing(revs);
    }
}
