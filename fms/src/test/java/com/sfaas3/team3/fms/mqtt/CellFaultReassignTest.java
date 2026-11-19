package com.sfaas3.team3.fms.mqtt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sfaas3.team3.fms.TestWorld;
import com.sfaas3.team3.fms.task.domain.Task;
import com.sfaas3.team3.fms.task.domain.TaskStatus;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * T3-27: 목적 셀 설비가 FAULT 이면 하역 도착 전까지 도착지를 S4 로 바꾼다(서지우 11/18 22:16 결정).
 * 현재 AGV 에 cancelOrder → FINISHED 확인 → 같은 orderId, 더 큰 orderUpdateId, 현재 노드(sequenceId 이어서)에서 S4 까지 order.
 * S4 를 못 쓰면(고장·점유·예약) 옮기지 않고 task 를 BLOCKED(CELL_FAULT)로 둔다. 복구돼도 되돌리지 않는다.
 */
class CellFaultReassignTest {
    static final JsonMapper JSON = JsonMapper.builder().build();
    static final String AGV = "AGV-B01";
    static final String TASK = "PLAN-1-1-1-L1";
    static final String ORDER_FILTER = "uagv/v2/ontrack/+/order";
    static final String INSTANT_FILTER = "uagv/v2/ontrack/+/instantActions";

    TestWorld w;
    InMemoryMessageBus bus;
    FmsMqttHandler handler;
    int n;

    @BeforeEach
    void setUp() {
        w = new TestWorld();
        bus = new InMemoryMessageBus();
        handler = new FmsMqttHandler(bus, w.board, w.fleet, w.dispatcher, VdaOrderBuilder.defaults(w.clock),
                new FmsMessages(w.clock), w.cells());
        handler.start();
    }

    // ---- 도우미 ----
    /** lastNodeSequenceId 를 넣은 state. */
    static String st(String orderId, String node, int seq, boolean driving, boolean loaded, List<String> remaining,
            String actions) {
        return ReassignLostAgvTest.state(orderId, node, driving, loaded, remaining, actions)
                .replaceFirst("\\{", "{\"lastNodeSequenceId\":" + seq + ",");
    }

    void report(String payload) {
        bus.publish(Topics.agvState(AGV), payload);
    }

    void equip(String equipId, String state, String body) {
        bus.publish(Topics.equipStatus(equipId), "{\"msg_id\":\"e" + (++n) + "\",\"ts\":\"2026-11-18T10:00:00+09:00\","
                + "\"equip_id\":\"" + equipId + "\",\"state\":\"" + state + "\",\"current_body_no\":"
                + (body == null ? "null" : "\"" + body + "\"") + "}");
    }

    Task task() {
        return w.board.task(TASK).orElseThrow();
    }

    /** 차 한 대가 B01 에 배정되어 BF 로 가는 중(TO_PICKUP). 도착지는 CARGO 의 기본 셀 S1. */
    void toPickup() {
        bus.publish(Topics.PLAN_RELEASED, FmsMqttHandlerTest.ONE_CAR_PLAN);
        ReassignLostAgvTest.state("", "P1", false, false, List.of(), "");
        report(ReassignLostAgvTest.state("", "P1", false, false, List.of(), ""));
        bus.publish(Topics.agvState("AGV-B02"), ReassignLostAgvTest.state("", "P2", false, false, List.of(), ""));
        handler.onBodyRegistered("PLAN-1", 1, "V1");
        handler.onStep("V1", "BF", "ARRIVE", null);
        assertEquals(AGV, task().agvId());
        assertEquals("S1", task().destination());
        report(st(TASK, "P1", 0, true, false, List.of("J1", "N_BF", "J2", "N_S1"), ""));
        assertEquals(TaskStatus.TO_PICKUP, task().status());
    }

    /** 싣고 BF 를 떠나 S1 로 가는 중(TO_DROPOFF, loads 있음). */
    void toDropoff() {
        toPickup();
        report(st(TASK, "N_BF", 4, false, false, List.of("N_BF", "J2", "N_S1"), ""));
        assertEquals(TaskStatus.LOADING, task().status());
        report(st(TASK, "N_BF", 4, true, true, List.of("J2", "N_S1"), ""));
        assertEquals(TaskStatus.TO_DROPOFF, task().status());
    }

    List<JsonNode> published(String topic) throws Exception {
        List<JsonNode> out = new ArrayList<>();
        for (String p : bus.publishedTo(topic)) {
            out.add(JSON.readTree(p));
        }
        return out;
    }

    List<JsonNode> ordersTo(String agv) throws Exception {
        return published(ORDER_FILTER).stream().filter(o -> agv.equals(o.get("serialNumber").asString())).toList();
    }

    List<JsonNode> instantsTo(String agv) throws Exception {
        return published(INSTANT_FILTER).stream().filter(o -> agv.equals(o.get("serialNumber").asString())).toList();
    }

    void cancelFinishes(String node, int seq, boolean loaded) throws Exception {
        String id = instantsTo(AGV).get(0).get("actions").get(0).get("actionId").asString();
        report(st(TASK, node, seq, false, loaded, List.of(), "{\"actionId\":\"" + id
                + "\",\"actionType\":\"cancelOrder\",\"actionStatus\":\"FINISHED\"}"));
    }

    // ---- 싣고 가는 AGV (정상) ----
    @Test
    void loadedAgvIsCancelledThenSentToS4FromItsCurrentNode() throws Exception {
        toDropoff();
        long before = task().revision();
        equip("S1-EQ1", "FAULT", null);

        assertEquals(1, instantsTo(AGV).size(), "먼저 취소");
        assertTrue(ordersTo(AGV).size() == 1, "새 order 는 취소 확인 뒤(지금까지는 처음 order 하나뿐)");
        assertEquals("S1", task().destination(), "취소 확인 전에는 바꾸지 않는다");

        cancelFinishes("J2", 6, true);

        assertEquals(2, ordersTo(AGV).size());
        JsonNode o = ordersTo(AGV).get(1);
        assertEquals(TASK, o.get("orderId").asString());
        assertTrue(o.get("orderUpdateId").asInt() > 0);
        assertEquals("J2", o.get("nodes").get(0).get("nodeId").asString(), "현재 노드에서 시작");
        assertEquals(6, o.get("nodes").get(0).get("sequenceId").asInt(), "lastNodeSequenceId 에서 이어서");
        JsonNode nodes = o.get("nodes");
        assertEquals("N_S4", nodes.get(nodes.size() - 1).get("nodeId").asString());
        assertTrue(nodes.toString().indexOf("N_BF") < 0, "이미 실었으니 출발지를 다시 지나지 않는다");

        assertEquals("S4", task().destination());
        assertEquals(TaskStatus.TO_DROPOFF, task().status());
        assertNull(task().blockCause());
        assertTrue(task().revision() > before);
        List<JsonNode> as = published(Topics.FMS_ASSIGNMENT);
        JsonNode a = as.get(as.size() - 1);
        assertEquals("REASSIGN_CELL_FAULT", a.get("reason").asString());
        assertEquals(AGV, a.get("agv_id").asString());
        assertEquals("S4", a.get("cell").asString());
    }

    // ---- 싣기 전 ----
    @Test
    void beforeLoadingTheOrderGoesViaPickupToS4() throws Exception {
        toPickup();
        equip("S1-EQ1", "FAULT", null);
        cancelFinishes("J1", 2, false);

        JsonNode o = ordersTo(AGV).get(1);
        List<String> ids = new ArrayList<>();
        o.get("nodes").forEach(x -> ids.add(x.get("nodeId").asString()));
        assertEquals("J1", ids.get(0));
        assertTrue(ids.contains("N_BF"), "싣기 전이라 출발지를 거친다");
        assertEquals("N_S4", ids.get(ids.size() - 1));
        assertEquals(2, o.get("nodes").get(0).get("sequenceId").asInt());
        assertEquals("S4", task().destination());
        assertEquals(AGV, task().agvId());
        assertTrue(task().status() == TaskStatus.ASSIGNED || task().status() == TaskStatus.TO_PICKUP);
    }

    @Test
    void destinationOfTheSecondLegFollows() throws Exception {
        toPickup();
        equip("S1-EQ1", "FAULT", null);
        cancelFinishes("J1", 2, false);
        assertEquals("S4", w.board.task("PLAN-1-1-1-L2").orElseThrow().source());
    }

    // ---- 같은 이벤트 두 번 ----
    @Test
    void repeatedFaultMessagesAreHandledOnce() throws Exception {
        toDropoff();
        equip("S1-EQ1", "FAULT", null);
        equip("S1-EQ1", "FAULT", null); // 새 msg_id 로 1초마다 오는 같은 상태
        String same = "{\"msg_id\":\"dup\",\"equip_id\":\"S1-EQ1\",\"state\":\"FAULT\"}";
        bus.publish(Topics.equipStatus("S1-EQ1"), same);
        bus.publish(Topics.equipStatus("S1-EQ1"), same);
        assertEquals(1, instantsTo(AGV).size());
        cancelFinishes("J2", 6, true);
        equip("S1-EQ1", "FAULT", null);
        assertEquals(2, ordersTo(AGV).size(), "처음 order + 새 order 하나");
        assertEquals(1, instantsTo(AGV).size());
    }

    // ---- FAULT 가 아니면 무시 ----
    @Test
    void otherStatesAreIgnored() throws Exception {
        toDropoff();
        equip("S1-EQ1", "RUN", null);
        equip("S1-EQ1", "IDLE", null);
        equip("S1-EQ1", "STOP", null);
        assertTrue(instantsTo(AGV).isEmpty());
        assertEquals("S1", task().destination());
    }

    @Test
    void faultOfAnotherCellDoesNothing() throws Exception {
        toDropoff();
        equip("S2-EQ1", "FAULT", null);
        assertTrue(instantsTo(AGV).isEmpty());
    }

    // ---- 하역 도착 후는 건드리지 않는다 ----
    @Test
    void afterArrivalAtTheCellNothingChanges() throws Exception {
        toDropoff();
        report(st(TASK, "N_S1", 8, false, true, List.of("N_S1"), "")); // 도착해 정차
        assertEquals(TaskStatus.UNLOADING, task().status());
        equip("S1-EQ1", "FAULT", null);
        assertTrue(instantsTo(AGV).isEmpty());
        assertEquals("S1", task().destination());
        assertEquals(TaskStatus.UNLOADING, task().status());
    }

    // ---- S4 가 안 되면 BLOCKED 로 두고 알린다 ----
    private void assertBlockedForCellFault() throws Exception {
        assertEquals(TaskStatus.BLOCKED, task().status());
        assertEquals("CELL_FAULT", task().blockCause());
        assertEquals("S1", task().destination());
        assertTrue(instantsTo(AGV).isEmpty(), "옮기지 않으니 취소도 보내지 않는다");
        assertEquals(1, ordersTo(AGV).size());
        List<JsonNode> tasks = published(Topics.FMS_TASK);
        JsonNode last = tasks.get(tasks.size() - 1);
        assertEquals("BLOCKED", last.get("status").asString());
        assertEquals("CELL_FAULT", last.get("block_cause").asString());
    }

    @Test
    void s4OccupiedBlocksTheTask() throws Exception {
        toDropoff();
        equip("S4-EQ1", "RUN", "VX");
        equip("S1-EQ1", "FAULT", null);
        assertBlockedForCellFault();
    }

    @Test
    void s4FaultedBlocksTheTask() throws Exception {
        toDropoff();
        equip("S4-EQ1", "FAULT", null);
        equip("S1-EQ1", "FAULT", null);
        assertBlockedForCellFault();
    }

    @Test
    void s4ReservedByAnotherTaskBlocksTheTask() throws Exception {
        toDropoff();
        // 두 번째 차량이 S4 를 목적지로 잡았다(S1 점유 중이라 넘침)
        bus.publish(Topics.PLAN_RELEASED, "{\"msg_id\":\"m2\",\"ts\":\"2026-11-16T10:00:00+09:00\",\"plan_id\":\"PLAN-2\","
                + "\"version\":1,\"items\":[{\"seq\":1,\"spec\":\"CARGO\",\"qty\":1,\"planned_start\":null,\"priority\":0}]}");
        handler.onBodyRegistered("PLAN-2", 1, "V2");
        handler.onStep("V2", "BF", "ARRIVE", null);
        assertEquals("S4", w.board.task("PLAN-2-1-1-L1").orElseThrow().destination());
        equip("S1-EQ1", "FAULT", null);
        assertEquals(TaskStatus.BLOCKED, task().status());
        assertEquals("CELL_FAULT", task().blockCause());
        assertTrue(instantsTo(AGV).isEmpty());
    }

    @Test
    void faultOfS4ItselfBlocksTasksHeadingThere() throws Exception {
        toDropoff();
        equip("S1-EQ1", "FAULT", null);
        cancelFinishes("J2", 6, true);
        assertEquals("S4", task().destination());
        equip("S4-EQ1", "FAULT", null); // 옮긴 곳도 고장: 또 옮길 곳이 없다
        assertEquals(TaskStatus.BLOCKED, task().status());
        assertEquals("CELL_FAULT", task().blockCause());
    }

    // ---- 복구해도 되돌리지 않는다 ----
    @Test
    void recoveryDoesNotMoveItBack() throws Exception {
        toDropoff();
        equip("S1-EQ1", "FAULT", null);
        cancelFinishes("J2", 6, true);
        int orders = ordersTo(AGV).size();
        equip("S1-EQ1", "RUN", null);
        equip("S1-EQ1", "IDLE", null);
        assertEquals("S4", task().destination());
        assertEquals(orders, ordersTo(AGV).size());
        assertEquals(1, instantsTo(AGV).size());
    }

    // ---- 취소가 안 끝나면 그대로 ----
    @Test
    void ifTheCancelNeverFinishesTheTaskKeepsItsOrder() throws Exception {
        toDropoff();
        equip("S1-EQ1", "FAULT", null);
        for (int i = 0; i < 12; i++) {
            w.clock.advance(Duration.ofSeconds(1));
            report(st(TASK, "J2", 6, true, true, List.of("J2", "N_S1"), ""));
            handler.tick();
        }
        assertEquals("S1", task().destination());
        assertEquals(1, ordersTo(AGV).size());
        assertEquals(TaskStatus.TO_DROPOFF, task().status());
    }
}
