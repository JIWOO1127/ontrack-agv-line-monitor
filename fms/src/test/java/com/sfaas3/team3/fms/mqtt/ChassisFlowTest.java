package com.sfaas3.team3.fms.mqtt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sfaas3.team3.fms.TestWorld;
import com.sfaas3.team3.fms.cell.domain.CellSelector.CellStatus;
import com.sfaas3.team3.fms.dispatch.domain.Dispatcher;
import com.sfaas3.team3.fms.dispatch.domain.Dispatcher.Round;
import com.sfaas3.team3.fms.task.domain.Task;
import com.sfaas3.team3.fms.task.domain.TaskStatus;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 셀 단계가 없는 사양(CHASSIS: BF → Q1)과 "한 task 의 오류가 다른 차량의 배차를 막지 않는다"(P0-1, P0-2).
 * 근거: 작업지시서 "CHASSIS 8번 단계 없음(BF → Q1)", interface.md §3.5 "CHASSIS 는 셀 단계가 없다".
 * 수정 전에는 CHASSIS 가 UNKNOWN_NODE 로 대기하거나, 설비 상태를 받은 뒤에는 NullPointerException 으로 배차 전체를 멈췄다.
 */
class ChassisFlowTest {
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

    static String plan(String planId, String... items) {
        return "{\"msg_id\":\"" + UUID.randomUUID() + "\",\"ts\":\"2026-11-16T10:00:00+09:00\",\"plan_id\":\"" + planId
                + "\",\"version\":1,\"items\":[" + String.join(",", items) + "]}";
    }

    static String item(int seq, String spec) {
        return "{\"seq\":" + seq + ",\"spec\":\"" + spec + "\",\"qty\":1,\"planned_start\":null,\"priority\":0}";
    }

    void idle(String agv, String node) {
        bus.publish(Topics.agvState(agv), "{\"orderId\":\"\",\"lastNodeId\":\"" + node + "\",\"driving\":false,"
                + "\"batteryState\":{\"batteryCharge\":80.0},\"errors\":[],\"nodeStates\":[],\"edgeStates\":[],"
                + "\"actionStates\":[]}");
    }

    void state(String agv, String orderId, String node, boolean driving, boolean remaining) {
        bus.publish(Topics.agvState(agv), "{\"orderId\":\"" + orderId + "\",\"lastNodeId\":\"" + node + "\",\"driving\":"
                + driving + ",\"batteryState\":{\"batteryCharge\":80.0},\"errors\":[],\"nodeStates\":"
                + (remaining ? "[{\"nodeId\":\"x\"}]" : "[]") + ",\"edgeStates\":[],\"actionStates\":[]}");
    }

    void arriveAtBf(String planId, int seq, String body) {
        bus.publish(Topics.VEHICLE_EVENT, InboundMessagesTest.registered(body, planId, seq));
        bus.publish(Topics.VEHICLE_EVENT,
                InboundMessagesTest.step(UUID.randomUUID().toString(), body, "BF", "ARRIVE", null));
    }

    List<JsonNode> orders() throws Exception {
        List<JsonNode> out = new ArrayList<>();
        for (String p : bus.publishedTo("uagv/v2/ontrack/+/order")) {
            out.add(JSON.readTree(p));
        }
        return out;
    }

    static List<String> nodes(JsonNode order) {
        List<String> ids = new ArrayList<>();
        order.get("nodes").forEach(n -> ids.add(n.get("nodeId").asString()));
        return ids;
    }

    // ---- P0-1: 셀 없는 사양은 BF → Q1 한 구간
    @Test
    void aSpecWithoutACellGetsOneTaskFromBfToInspection() {
        w.board.applyPlan(TestWorld.plan("PC", 1, TestWorld.item(1, "CHASSIS", 2, 0), TestWorld.item(2, "CARGO", 1, 0)));
        List<Task> chassis = w.board.tasks().stream().filter(t -> "CHASSIS".equals(t.spec())).toList();
        assertEquals(2, chassis.size(), "차 1대당 task 1건(셀 단계 없음)");
        for (Task t : chassis) {
            assertEquals(1, t.leg());
            assertEquals("BF", t.source());
            assertEquals("Q1", t.destination(), "도착은 검사 스테이션");
            assertTrue(t.taskId().endsWith("-L1"));
        }
        assertEquals(2, w.board.tasks().stream().filter(t -> "CARGO".equals(t.spec())).count(),
                "셀이 있는 사양은 그대로 2건");
    }

    @Test
    void chassisIsDispatchedFromBfToInspectionAndCompletesWithoutASecondLeg() throws Exception {
        idle("AGV-B01", "P1");
        bus.publish(Topics.PLAN_RELEASED, plan("PC", item(1, "CHASSIS")));
        arriveAtBf("PC", 1, "PV5-261116-9201");

        List<JsonNode> orders = orders();
        assertEquals(1, orders.size());
        assertEquals("PC-1-1-L1", orders.get(0).get("orderId").asString());
        List<String> path = nodes(orders.get(0));
        assertEquals("N_BF", path.get(path.indexOf("N_BF")), "출발지 BF 를 지난다");
        assertEquals("N_Q1", path.get(path.size() - 1), "도착은 검사 라인 Q1");

        String id = "PC-1-1-L1";
        state("AGV-B01", id, "P1", true, true);
        state("AGV-B01", id, "N_BF", false, true);
        state("AGV-B01", id, "N_BF", true, true);
        state("AGV-B01", id, "N_Q1", false, true);
        state("AGV-B01", id, "N_Q1", false, false);
        assertEquals(TaskStatus.COMPLETED, w.board.task(id).orElseThrow().status());
        assertEquals(1, w.board.tasks().size(), "두 번째 구간 task 가 없다");

        JsonNode last = null;
        for (String p : bus.publishedTo(Topics.FMS_TASK)) {
            last = JSON.readTree(p);
        }
        assertNotNull(last);
        assertEquals("COMPLETED", last.get("status").asString());
        assertEquals("BF", last.get("from_station").asString());
        assertEquals("Q1", last.get("to_station").asString());
    }

    // ---- P0-2: CHASSIS 가 있어도 다른 차량 배차가 멈추지 않는다(설비 상태를 받은 뒤에도)
    @Test
    void aChassisInTheQueueNoLongerBlocksTheOtherCars() throws Exception {
        idle("AGV-B01", "P1");
        idle("AGV-B02", "P2");
        bus.publish(Topics.equipStatus("S2-EQ1"), InboundMessagesTest.equip("S2-EQ1", "RUN", null));
        bus.publish(Topics.PLAN_RELEASED, plan("PX", item(1, "CHASSIS"), item(2, "CARGO")));
        bus.publish(Topics.VEHICLE_EVENT, InboundMessagesTest.registered("PV5-261116-9301", "PX", 1));
        bus.publish(Topics.VEHICLE_EVENT, InboundMessagesTest.registered("PV5-261116-9302", "PX", 2));
        bus.publish(Topics.VEHICLE_EVENT,
                InboundMessagesTest.step(UUID.randomUUID().toString(), "PV5-261116-9301", "BF", "ARRIVE", null));
        bus.publish(Topics.VEHICLE_EVENT,
                InboundMessagesTest.step(UUID.randomUUID().toString(), "PV5-261116-9302", "BF", "ARRIVE", null));
        handler.tick();

        List<JsonNode> orders = orders();
        assertEquals(2, orders.size(), "CHASSIS 와 CARGO 모두 order 가 나간다");
        assertTrue(orders.stream().anyMatch(o -> "PX-2-1-L1".equals(o.get("orderId").asString())), "CARGO 배차");
        assertTrue(orders.stream().anyMatch(o -> "PX-1-1-L1".equals(o.get("orderId").asString())), "CHASSIS 배차");
        assertEquals(0, handler.malformed());
    }

    // ---- P0-2: 한 task 를 처리하다 예외가 나도 나머지 task 는 배정된다
    @Test
    void anErrorWhileHandlingOneTaskOnlyMakesThatTaskWait() {
        w.idleAt("AGV-B01", "P1");
        w.idleAt("AGV-B02", "P2");
        w.board.applyPlan(TestWorld.plan("PE", 1, TestWorld.item(1, "CARGO", 1, 0), TestWorld.item(2, "PASSENGER", 1, 0)));
        for (int seq = 1; seq <= 2; seq++) {
            String body = "PV5-E-" + seq;
            w.board.registerBody("PE", seq, body);
            w.board.onStep(body, "BF", "ARRIVE", null);
        }
        // CARGO 의 기본 셀(S1) 상태를 읽다가 예외가 나는 상황
        Round r = w.dispatcher.dispatch(w.board, w.fleet, id -> {
            if (id.equals("S1")) {
                throw new IllegalStateException("설비 상태 읽기 실패(시험)");
            }
            return new CellStatus(id, false, false);
        });
        assertEquals(1, r.assignments().size(), "다른 task(PASSENGER)는 배정된다");
        assertEquals("PE-2-1-L1", r.assignments().get(0).task().taskId());
        assertEquals(1, r.waiting().size());
        assertEquals("PE-1-1-L1", r.waiting().get(0).taskId());
        assertEquals(Dispatcher.INTERNAL_ERROR, r.waiting().get(0).reason());
        assertEquals(TaskStatus.PLANNED, w.board.task("PE-1-1-L1").orElseThrow().status(), "실패한 task 는 그대로 PLANNED");
        assertFalse(r.assignments().isEmpty());
    }
}
