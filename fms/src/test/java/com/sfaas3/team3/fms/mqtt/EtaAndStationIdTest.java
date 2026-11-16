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
}
