package com.sfaas3.team3.fms.mqtt;

import static org.junit.jupiter.api.Assertions.*;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import com.sfaas3.team3.fms.TestWorld;
import com.sfaas3.team3.fms.task.domain.TaskStatus;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 구독 → 도메인 → 발행. 브로커 없이 가짜 버스(InMemoryMessageBus)로 검증한다. 상대 시스템(AGV 시뮬레이터 등)은 가짜. */
class FmsMqttHandlerTest {
    static final JsonMapper JSON = JsonMapper.builder().build();

    TestWorld w;
    InMemoryMessageBus bus;
    FmsMqttHandler handler;

    @BeforeEach
    void setUp() {
        w = new TestWorld();
        bus = new InMemoryMessageBus();
        handler = new FmsMqttHandler(bus, w.board, w.fleet, w.dispatcher, VdaOrderBuilder.defaults(w.clock),
                new FmsMessages(w.clock), w.cells());
        handler.start();
    }

    // ---- 헬퍼
    static final String ONE_CAR_PLAN = "{\"msg_id\":\"m\",\"ts\":\"2026-11-16T10:00:00+09:00\",\"plan_id\":\"PLAN-1\","
            + "\"version\":1,\"items\":[{\"seq\":1,\"spec\":\"CARGO\",\"qty\":1,\"planned_start\":null,\"priority\":0}]}";

    void state(String agv, String orderId, String node, boolean driving, boolean remaining) {
        String order = orderId == null ? "\"\"" : "\"" + orderId + "\"";
        bus.publish(Topics.agvState(agv), "{\"orderId\":" + order + ",\"lastNodeId\":\"" + node + "\",\"driving\":" + driving
                + ",\"batteryState\":{\"batteryCharge\":80.0},\"errors\":[],\"nodeStates\":"
                + (remaining ? "[{\"nodeId\":\"x\"}]" : "[]") + ",\"edgeStates\":[],\"actionStates\":[]}");
    }

    void idle(String agv, String node) {
        state(agv, null, node, false, false);
    }

    List<JsonNode> published(String topic) throws Exception {
        List<JsonNode> out = new ArrayList<>();
        for (String p : bus.publishedTo(topic)) {
            out.add(JSON.readTree(p));
        }
        return out;
    }

    List<JsonNode> orders() throws Exception {
        return published("uagv/v2/ontrack/+/order");
    }

    // ---- plan
    @Test
    void planMessageCreatesPlannedTasksAndPublishesThemToTheScreen() throws Exception {
        bus.publish(Topics.PLAN_RELEASED, MqttParsersTest.PLAN_EXAMPLE);
        assertEquals(16, w.board.tasks().size(), "(6+2)대 × 2건");
        List<JsonNode> tasks = published(Topics.FMS_TASK);
        assertEquals(16, tasks.size());
        assertTrue(tasks.stream().allMatch(t -> t.get("status").asString().equals("PLANNED")));
        JsonNode first = tasks.get(0);
        assertEquals("PLAN-261116-01-1-1-L1", first.get("task_id").asString());
        assertEquals("PLAN-261116-01", first.get("plan_id").asString());
        assertEquals("CARGO", first.get("spec").asString());
        assertEquals(1, first.get("leg").asInt());
        assertEquals("BF", first.get("source").asString());
        assertEquals("BODY_TRANSFER", first.get("type").asString());
        assertEquals("BF", first.get("from_station").asString(), "역 ID 변환이 없으면 구역 ID 그대로");
        assertFalse(first.get("msg_id").asString().isBlank(), "계약: 모든 메시지에 msg_id");
        assertTrue(first.has("body_no") && first.has("eta_s"));
        assertTrue(first.get("agv_id").isNull());
        assertTrue(first.has("eta_s"));
        assertTrue(orders().isEmpty(), "아직 출발 조건이 없으니 AGV 에 order 를 보내지 않는다");
    }

    @Test
    void theSameRetainedPlanDeliveredTwiceCreatesNothingNew() throws Exception {
        bus.publish(Topics.PLAN_RELEASED, MqttParsersTest.PLAN_EXAMPLE);
        bus.publish(Topics.PLAN_RELEASED, MqttParsersTest.PLAN_EXAMPLE);
        assertEquals(16, w.board.tasks().size());
        assertEquals(16, bus.publishedTo(Topics.FMS_TASK).size(), "재수신은 발행도 없다");
        assertEquals(0, handler.malformed());
    }

    // ---- 전체 흐름
    @Test
    void fullFlowFromPlanToCompletedTasksOverMqtt() throws Exception {
        bus.publish(Topics.PLAN_RELEASED, ONE_CAR_PLAN);
        idle("AGV-B01", "P1");
        idle("AGV-B02", "P2");
        idle("AGV-B03", "P3");

        handler.onBodyRegistered("PLAN-1", 1, "PV5-261116-0001");
        assertTrue(orders().isEmpty());
        handler.onStep("PV5-261116-0001", "BF", "ARRIVE", null); // 차가 BF 도착 → leg 1 출발

        List<JsonNode> orders = orders();
        assertEquals(1, orders.size(), "가장 가까운 AGV 한 대에만");
        JsonNode o = orders.get(0);
        assertEquals("AGV-B01", o.get("serialNumber").asString());
        assertEquals("PLAN-1-1-1-L1", o.get("orderId").asString(), "orderId = task_id");
        List<String> nodes = new ArrayList<>();
        o.get("nodes").forEach(n -> nodes.add(n.get("nodeId").asString()));
        assertEquals(List.of("P1", "J1", "N_BF", "J1", "J2", "N_S1"), nodes);
        assertEquals("uagv/v2/ontrack/AGV-B01/order", bus.published().stream().filter(m -> m[0].endsWith("/order")).findFirst().orElseThrow()[0]);

        JsonNode a = published(Topics.FMS_ASSIGNMENT).get(0);
        assertEquals("NEAREST", a.get("reason").asString());
        assertEquals("AGV-B01", a.get("agv_id").asString());
        assertTrue(a.has("prev_agv_id") && a.has("detail") && a.has("msg_id"));
        assertEquals(7.0, a.get("pickup_distance_m").asDouble(), 1e-9);
        assertEquals(TaskStatus.ASSIGNED, w.board.task("PLAN-1-1-1-L1").orElseThrow().status());

        // AGV 시뮬레이터가 order 대로 움직인다고 가정한 state 들
        String id = "PLAN-1-1-1-L1";
        state("AGV-B01", id, "P1", true, true);
        assertEquals(TaskStatus.TO_PICKUP, status(id));
        state("AGV-B01", id, "N_BF", false, true);
        assertEquals(TaskStatus.LOADING, status(id));
        state("AGV-B01", id, "N_BF", true, true);
        assertEquals(TaskStatus.TO_DROPOFF, status(id));
        state("AGV-B01", id, "N_S1", false, true);
        assertEquals(TaskStatus.UNLOADING, status(id));
        state("AGV-B01", id, "N_S1", false, false); // 남은 노드 없음 = order 완료
        assertEquals(TaskStatus.COMPLETED, status(id));
        assertEquals("COMPLETED", lastTaskStatus(id));

        // 셀 단계가 끝나면(OK) leg 2 출발: 셀 안에서 쉬고 있는 B01 이 가장 가깝다
        handler.onStep("PV5-261116-0001", "S1", "END", "OK");
        List<JsonNode> all = orders();
        assertEquals(2, all.size());
        JsonNode second = all.get(1);
        assertEquals("PLAN-1-1-1-L2", second.get("orderId").asString());
        assertEquals("AGV-B01", second.get("serialNumber").asString());
        List<String> nodes2 = new ArrayList<>();
        second.get("nodes").forEach(n -> nodes2.add(n.get("nodeId").asString()));
        assertEquals(List.of("N_S1", "J2", "J3", "N_Q1"), nodes2);
        // B01 이 이전 order(L1) 완료 상태를 계속 보고해도 새 task(L2)에는 영향이 없다
        state("AGV-B01", id, "N_S1", false, false);
        assertEquals(TaskStatus.ASSIGNED, status("PLAN-1-1-1-L2"));
    }

    @Test
    void duplicateVehicleEventsProduceExactlyOneOrder() throws Exception {
        bus.publish(Topics.PLAN_RELEASED, ONE_CAR_PLAN);
        idle("AGV-B01", "P1");
        idle("AGV-B02", "P2");
        for (int i = 0; i < 3; i++) {
            handler.onBodyRegistered("PLAN-1", 1, "V1");
            handler.onStep("V1", "BF", "ARRIVE", null);
        }
        assertEquals(1, orders().size());
        assertEquals(1, published(Topics.FMS_ASSIGNMENT).size());
        long assigned = published(Topics.FMS_TASK).stream().filter(t -> t.get("status").asString().equals("ASSIGNED")).count();
        assertEquals(1, assigned);
    }

    @Test
    void waitsWithoutAnIdleAgvAndSendsTheOrderWhenOneAppears() throws Exception {
        bus.publish(Topics.PLAN_RELEASED, ONE_CAR_PLAN);
        handler.onBodyRegistered("PLAN-1", 1, "V1");
        handler.onStep("V1", "BF", "ARRIVE", null);
        assertTrue(orders().isEmpty(), "쉬는 AGV 없음 → 대기");
        assertEquals(TaskStatus.PLANNED, status("PLAN-1-1-1-L1"));
        assertTrue(w.board.task("PLAN-1-1-1-L1").orElseThrow().ready());

        idle("AGV-B02", "P2");
        assertEquals("AGV-B02", orders().get(0).get("serialNumber").asString());
    }

    // ---- 통신 끊김
    @Test
    void lostAgvBlocksItsTaskAndRecoveryResumesIt() throws Exception {
        bus.publish(Topics.PLAN_RELEASED, ONE_CAR_PLAN);
        idle("AGV-B01", "P1");
        handler.onBodyRegistered("PLAN-1", 1, "V1");
        handler.onStep("V1", "BF", "ARRIVE", null);
        state("AGV-B01", "PLAN-1-1-1-L1", "P1", true, true);
        assertEquals(TaskStatus.TO_PICKUP, status("PLAN-1-1-1-L1"));
        handler.tick(); // 기준선

        w.clock.advance(Duration.ofSeconds(6)); // state 가 5초 넘게 안 옴
        handler.tick();
        assertEquals(TaskStatus.BLOCKED, status("PLAN-1-1-1-L1"));
        assertEquals("BLOCKED", lastTaskStatus("PLAN-1-1-1-L1"));
        assertEquals("AGV_LOST", w.board.task("PLAN-1-1-1-L1").orElseThrow().blockCause());

        state("AGV-B01", "PLAN-1-1-1-L1", "J1", true, true); // 복구
        assertEquals(TaskStatus.TO_PICKUP, status("PLAN-1-1-1-L1"), "재개 뒤 이 보고의 진행이 반영된다");
        assertEquals("TO_PICKUP", lastTaskStatus("PLAN-1-1-1-L1"));
    }

    @Test
    void connectionBrokenBlocksImmediately() throws Exception {
        bus.publish(Topics.PLAN_RELEASED, ONE_CAR_PLAN);
        idle("AGV-B01", "P1");
        handler.onBodyRegistered("PLAN-1", 1, "V1");
        handler.onStep("V1", "BF", "ARRIVE", null);
        handler.tick();
        bus.publish(Topics.agvConnection("AGV-B01"), "{\"connectionState\":\"CONNECTIONBROKEN\"}");
        assertEquals(TaskStatus.BLOCKED, status("PLAN-1-1-1-L1"));
        bus.publish(Topics.agvConnection("AGV-B01"), "{\"connectionState\":\"ONLINE\"}");
        assertEquals(TaskStatus.ASSIGNED, status("PLAN-1-1-1-L1"), "연결이 돌아오면 원래 단계로");
    }

    @Test
    void aLostAgvIsNotGivenNewWork() throws Exception {
        bus.publish(Topics.PLAN_RELEASED, ONE_CAR_PLAN);
        idle("AGV-B01", "P1");
        handler.tick();
        w.clock.advance(Duration.ofSeconds(6));
        handler.onBodyRegistered("PLAN-1", 1, "V1");
        handler.onStep("V1", "BF", "ARRIVE", null);
        assertTrue(orders().isEmpty(), "끊긴 AGV 에는 order 를 보내지 않는다");
    }

    // ---- 잘못된 입력
    @Test
    void malformedAndUnknownMessagesAreCountedNotFatal() throws Exception {
        bus.publish(Topics.PLAN_RELEASED, "garbage");
        bus.publish(Topics.PLAN_RELEASED, "{\"plan_id\":\"P\",\"version\":1,\"items\":[{\"seq\":1,\"spec\":\"C\",\"qty\":0}]}");
        bus.publish(Topics.agvState("AGV-B01"), "not json");
        bus.publish(Topics.agvConnection("AGV-B01"), "{\"connectionState\":\"???\"}");
        assertEquals(4, handler.malformed());
        assertEquals(0, w.board.tasks().size());

        idle("AGV-GHOST", "P1");                                                          // 등록되지 않은 AGV
        bus.publish(Topics.agvConnection("AGV-GHOST"), "{\"connectionState\":\"ONLINE\"}");
        assertEquals(2, handler.ignored());
        assertTrue(w.fleet.snapshot("AGV-GHOST").isEmpty());
    }

    // ---- 헬퍼
    TaskStatus status(String taskId) {
        return w.board.task(taskId).orElseThrow().status();
    }

    String lastTaskStatus(String taskId) throws Exception {
        String last = null;
        for (JsonNode t : published(Topics.FMS_TASK)) {
            if (t.get("task_id").asString().equals(taskId)) {
                last = t.get("status").asString();
            }
        }
        return last;
    }
}
