package com.sfaas3.team3.fms.mqtt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sfaas3.team3.fms.TestWorld;
import com.sfaas3.team3.fms.masterdata.domain.MasterData.KitPolicy;
import com.sfaas3.team3.fms.task.domain.Task;
import com.sfaas3.team3.fms.task.domain.TaskStatus;
import com.sfaas3.team3.fms.task.domain.TaskType;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** T3-45: 키트 공급 task 는 쉬는 부품 AGV(AGV-P01·P02)에만, 차체 task 는 차체 AGV 에만 배정한다. */
class KitSupplyDispatchTest {
    static final JsonMapper JSON = JsonMapper.builder().build();
    static final List<KitPolicy> POLICIES = List.of(
            new KitPolicy("S2", "KIT-S2", 6, 8, 3, 5), new KitPolicy("S1", "KIT-S1", 6, 8, 3, 3));

    TestWorld w;
    InMemoryMessageBus bus;
    FmsMqttHandler handler;
    int n = 0;

    @BeforeEach
    void setUp() {
        w = new TestWorld();
        bus = new InMemoryMessageBus();
        handler = new FmsMqttHandler(bus, w.board, w.fleet, w.dispatcher, VdaOrderBuilder.defaults(w.clock),
                new FmsMessages(w.clock), w.cells(),
                (zone, kit) -> POLICIES.stream().filter(p -> p.zoneId().equals(zone) && p.kitCode().equals(kit)).findFirst());
        handler.start();
    }

    void state(String agv, String orderId, String node, boolean driving, boolean remaining) {
        String order = orderId == null ? "\"\"" : "\"" + orderId + "\"";
        bus.publish(Topics.agvState(agv), "{\"orderId\":" + order + ",\"lastNodeId\":\"" + node + "\",\"driving\":" + driving
                + ",\"batteryState\":{\"batteryCharge\":80.0},\"errors\":[],\"nodeStates\":"
                + (remaining ? "[{\"nodeId\":\"x\"}]" : "[]") + ",\"edgeStates\":[],\"actionStates\":[]}");
    }

    void idle(String agv, String node) {
        state(agv, null, node, false, false);
    }

    void consumed(String zone, String kit, int stock, String ts) {
        bus.publish(Topics.equipEvent(zone + "-EQ1"),
                KitEventHandlerTest.consumed("m" + (n++), ts, zone + "-EQ1", kit, stock));
    }

    List<Task> kitTasks() {
        return w.board.tasks().stream().filter(t -> t.type() == TaskType.KIT_SUPPLY).toList();
    }

    List<JsonNode> published(String topic) throws Exception {
        List<JsonNode> out = new ArrayList<>();
        for (String p : bus.publishedTo(topic)) {
            out.add(JSON.readTree(p));
        }
        return out;
    }

    void runToCompleted(Task t) {
        String id = t.taskId();
        state("AGV-P01", id, "N_BF", false, true);
        state("AGV-P01", id, "PX", false, true);
        state("AGV-P01", id, "PX", true, true);
        state("AGV-P01", id, "PY", false, true);
        state("AGV-P01", id, "PY", false, false);
    }

    @Test
    void idlePartsAgvGetsTheKitTaskWithAPartsRoute() throws Exception {
        idle("AGV-P01", "N_BF");
        consumed("S2", "KIT-S2", 3, "2026-11-16T10:00:00+09:00");
        Task t = kitTasks().get(0);
        assertEquals(TaskStatus.ASSIGNED, t.status());
        assertEquals("AGV-P01", t.agvId());
        List<JsonNode> orders = published("uagv/v2/ontrack/+/order");
        assertEquals(1, orders.size());
        assertEquals(t.taskId(), orders.get(0).get("orderId").asString());
        assertEquals("AGV-P01", orders.get(0).get("serialNumber").asString());
        List<String> nodes = new ArrayList<>();
        orders.get(0).get("nodes").forEach(x -> nodes.add(x.get("nodeId").asString()));
        assertEquals(List.of("N_BF", "PX", "PY"), nodes, "현재 위치 → 키팅대 → 셀 남쪽 도킹");
        JsonNode a = published(Topics.FMS_ASSIGNMENT).get(0);
        assertEquals("AGV-P01", a.get("agv_id").asString());
        assertEquals("NEAREST", a.get("reason").asString());
    }

    @Test
    void bodyAgvsNeverTakeAKitTaskEvenWhenNoPartsAgvIsFree() {
        idle("AGV-B01", "N_BF");
        idle("AGV-B02", "J1");
        consumed("S2", "KIT-S2", 3, "2026-11-16T10:00:00+09:00");
        Task t = kitTasks().get(0);
        assertEquals(TaskStatus.PLANNED, t.status());
        assertNull(t.agvId());
        assertTrue(bus.publishedTo("uagv/v2/ontrack/+/order").isEmpty());
    }

    @Test
    void partsAgvNeverTakesABodyTask() {
        idle("AGV-P01", "N_BF");
        bus.publish(Topics.PLAN_RELEASED, "{\"msg_id\":\"p\",\"ts\":\"2026-11-16T10:00:00+09:00\",\"plan_id\":\"PLAN-1\","
                + "\"version\":1,\"items\":[{\"seq\":1,\"spec\":\"CARGO\",\"qty\":1,\"planned_start\":null,\"priority\":0}]}");
        bus.publish(Topics.VEHICLE_EVENT, "{\"msg_id\":\"v1\",\"ts\":\"2026-11-16T10:00:01+09:00\",\"event_type\":\"BODY_REGISTERED\","
                + "\"body_no\":\"B1\",\"spec\":\"CARGO\",\"plan_id\":\"PLAN-1\",\"plan_seq\":1}");
        bus.publish(Topics.VEHICLE_EVENT, "{\"msg_id\":\"v2\",\"ts\":\"2026-11-16T10:00:02+09:00\",\"event_type\":\"STEP\","
                + "\"body_no\":\"B1\",\"step_id\":\"BF\",\"phase\":\"ARRIVE\"}");
        assertTrue(w.board.tasks().stream().anyMatch(t -> t.ready()), "차체 task 는 출발 조건이 충족됐다");
        assertTrue(w.board.tasks().stream().noneMatch(t -> "AGV-P01".equals(t.agvId())), "차체 task 는 부품 AGV 에 가지 않는다");
    }

    @Test
    void oneKitTaskPerPartsAgvAndTheNextWaits() {
        idle("AGV-P01", "N_BF");
        consumed("S2", "KIT-S2", 3, "2026-11-16T10:00:00+09:00");
        consumed("S1", "KIT-S1", 3, "2026-11-16T10:00:01+09:00");
        assertEquals(2, kitTasks().size());
        assertEquals(1, kitTasks().stream().filter(t -> t.status() == TaskStatus.ASSIGNED).count());
        assertEquals(1, kitTasks().stream().filter(t -> t.status() == TaskStatus.PLANNED).count());
    }

    @Test
    void kitTaskRunsThroughToCompletedAndFreesTheAgv() throws Exception {
        idle("AGV-P01", "N_BF");
        consumed("S2", "KIT-S2", 3, "2026-11-16T10:00:00+09:00");
        Task t = kitTasks().get(0);
        String id = t.taskId();
        state("AGV-P01", id, "N_BF", false, true);
        assertEquals(TaskStatus.TO_PICKUP, t.status());
        state("AGV-P01", id, "PX", false, true);
        assertEquals(TaskStatus.LOADING, t.status(), "키팅대에서 싣는다");
        state("AGV-P01", id, "PX", true, true);
        assertEquals(TaskStatus.TO_DROPOFF, t.status());
        state("AGV-P01", id, "PY", false, true);
        assertEquals(TaskStatus.UNLOADING, t.status(), "셀 남쪽 도킹에서 내린다");
        state("AGV-P01", id, "PY", false, false);
        assertEquals(TaskStatus.COMPLETED, t.status());
        List<JsonNode> msgs = published(Topics.FMS_TASK);
        JsonNode last = msgs.get(msgs.size() - 1);
        assertEquals("COMPLETED", last.get("status").asString());
        assertEquals("KIT_SUPPLY", last.get("type").asString());
        assertEquals("KIT-S2", last.get("kit_code").asString());
        assertEquals(5, last.get("qty").asInt());
        assertEquals("ST-S2-S", last.get("to_station").asString());
        assertFalse(w.board.busyAgvs().contains("AGV-P01"));
    }

    @Test
    void waitingKitTaskGoesOutOnceTheAgvIsFreeAgain() {
        idle("AGV-P01", "N_BF");
        consumed("S2", "KIT-S2", 3, "2026-11-16T10:00:00+09:00");
        consumed("S1", "KIT-S1", 3, "2026-11-16T10:00:01+09:00");
        Task first = kitTasks().stream().filter(t -> t.status() == TaskStatus.ASSIGNED).findFirst().orElseThrow();
        runToCompleted(first);
        assertEquals(TaskStatus.COMPLETED, first.status());
        Task second = kitTasks().stream().filter(t -> t != first).findFirst().orElseThrow();
        assertEquals(TaskStatus.ASSIGNED, second.status(), "AGV 가 비자마자 대기 중이던 task 가 나간다");
        assertEquals("AGV-P01", second.agvId());
    }
}
