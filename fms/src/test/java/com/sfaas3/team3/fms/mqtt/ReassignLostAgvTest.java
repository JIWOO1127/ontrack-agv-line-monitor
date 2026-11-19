package com.sfaas3.team3.fms.mqtt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
 * T3-27: 통신이 끊긴 AGV 의 task 자동 재배정(interface.md §3.9 4-1, A 방식).
 * 끊김 판정 5초 + 재배정 대기 10초(마지막 state 기준 15초) 뒤, 적재 전이고 픽업 노드로 가는 중일 때만 다른 AGV 에 넘긴다.
 */
class ReassignLostAgvTest {
    static final JsonMapper JSON = JsonMapper.builder().build();
    static final String LOST = "AGV-B01";
    static final String NEW = "AGV-B02";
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
    /** nodeStates 에 남은 노드를 nodeId 로 담는다. loads, orderId, actionStates 는 인자. */
    static String state(String orderId, String node, boolean driving, boolean loaded, List<String> remaining,
            String actions) {
        StringBuilder ns = new StringBuilder();
        for (String r : remaining) {
            ns.append(ns.length() == 0 ? "" : ",").append("{\"nodeId\":\"").append(r).append("\"}");
        }
        return "{\"orderId\":\"" + orderId + "\",\"lastNodeId\":\"" + node + "\",\"driving\":" + driving
                + ",\"loads\":" + (loaded ? "[{\"loadId\":\"V1\"}]" : "[]")
                + ",\"batteryState\":{\"batteryCharge\":80.0},\"errors\":[]"
                + ",\"nodeStates\":[" + ns + "],\"edgeStates\":" + (remaining.isEmpty() ? "[]" : "[{}]")
                + ",\"actionStates\":[" + actions + "]}";
    }

    void report(String agv, String payload) {
        bus.publish(Topics.agvState(agv), payload);
    }

    void idle(String agv, String node) {
        report(agv, state("", node, false, false, List.of(), ""));
    }

    /** 1초씩 흐르게 한다. 지정한 AGV 들은 매초 쉬는 보고를 보내 살아 있게 한다. */
    void advance(int seconds, String... alive) {
        for (int i = 0; i < seconds; i++) {
            w.clock.advance(Duration.ofSeconds(1));
            for (String a : alive) {
                idle(a, NEW.equals(a) ? "P2" : "P3");
            }
            handler.tick();
        }
    }

    /** 차 한 대(V1)를 만들고 LOST(B01) 가 맡아 픽업 노드(N_BF)로 가는 중인 상태까지. */
    void setUpAssignedToLost() {
        bus.publish(Topics.PLAN_RELEASED, FmsMqttHandlerTest.ONE_CAR_PLAN);
        idle(LOST, "P1");
        idle(NEW, "P2");
        handler.onBodyRegistered("PLAN-1", 1, "V1");
        handler.onStep("V1", "BF", "ARRIVE", null);
        assertEquals(LOST, task().agvId());
    }

    /** 끊기기 전 마지막 state: 픽업 노드(N_BF)로 주행 중이고 싣지 않았다. */
    void lastStateHeadingToPickup() {
        report(LOST, state(TASK, "P1", true, false, List.of("J1", "N_BF"), ""));
        assertEquals(TaskStatus.TO_PICKUP, task().status());
    }

    Task task() {
        return w.board.task(TASK).orElseThrow();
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

    // ---- 1. 정상 재배정: 마지막 state 로부터 15초 뒤 ----
    @Test
    void reassignsToAnotherAgvFifteenSecondsAfterTheLastState() throws Exception {
        setUpAssignedToLost();
        lastStateHeadingToPickup();
        handler.tick(); // 기준선
        long before = task().revision();

        advance(6, NEW);
        assertEquals(TaskStatus.BLOCKED, task().status(), "5초 넘게 안 오면 막힘");
        assertEquals("AGV_LOST", task().blockCause());
        advance(8, NEW); // 14초
        assertEquals(TaskStatus.BLOCKED, task().status(), "15초가 되기 전에는 기다린다");
        assertTrue(ordersTo(NEW).isEmpty());

        advance(1, NEW); // 15초
        assertEquals(TaskStatus.ASSIGNED, task().status());
        assertEquals(NEW, task().agvId());
        assertNull(task().blockCause());
        assertTrue(task().revision() > before, "재배정 때 revision 이 오른다");

        List<JsonNode> orders = ordersTo(NEW);
        assertEquals(1, orders.size());
        JsonNode o = orders.get(0);
        assertEquals(TASK, o.get("orderId").asString());
        assertTrue(o.get("orderUpdateId").asInt() > 0, "기존 시도(0)보다 큰 orderUpdateId");
        assertEquals(0, o.get("nodes").get(0).get("sequenceId").asInt(), "새 AGV 는 sequenceId 0 부터");
        assertEquals("P2", o.get("nodes").get(0).get("nodeId").asString(), "새 AGV 의 현재 위치에서 시작");

        JsonNode a = published(Topics.FMS_ASSIGNMENT).get(published(Topics.FMS_ASSIGNMENT).size() - 1);
        assertEquals("REASSIGN_AGV_LOST", a.get("reason").asString());
        assertEquals(LOST, a.get("prev_agv_id").asString());
        assertEquals(NEW, a.get("agv_id").asString());
        List<JsonNode> tasks = published(Topics.FMS_TASK);
        assertEquals("ASSIGNED", tasks.get(tasks.size() - 1).get("status").asString());
    }

    // ---- 2. 같은 이벤트·점검이 여러 번 와도 한 번만 ----
    @Test
    void repeatedTicksReassignOnlyOnce() throws Exception {
        setUpAssignedToLost();
        lastStateHeadingToPickup();
        handler.tick();
        advance(15, NEW);
        long rev = task().revision();
        int assignments = published(Topics.FMS_ASSIGNMENT).size();

        advance(10, NEW);
        handler.tick();
        handler.tick();
        assertEquals(1, ordersTo(NEW).size());
        assertEquals(assignments, published(Topics.FMS_ASSIGNMENT).size());
        assertEquals(rev, task().revision(), "더 올리지 않는다");
        assertEquals(NEW, task().agvId());
    }

    // ---- 4. 자동 재배정하면 안 되는 경우: BLOCKED(AGV_LOST) 로 둔다 ----
    private void assertStaysBlocked() throws Exception {
        advance(30, NEW);
        assertEquals(TaskStatus.BLOCKED, task().status());
        assertEquals("AGV_LOST", task().blockCause());
        assertEquals(LOST, task().agvId());
        assertTrue(ordersTo(NEW).isEmpty());
    }

    @Test
    void loadedAgvIsNotReassigned() throws Exception {
        setUpAssignedToLost();
        report(LOST, state(TASK, "P1", true, true, List.of("J1", "N_BF"), ""));
        handler.tick();
        assertStaysBlocked();
    }

    @Test
    void agvThatArrivedAtPickupIsNotReassigned() throws Exception {
        setUpAssignedToLost();
        report(LOST, state(TASK, "N_BF", false, false, List.of("N_BF"), "")); // 도착해 정차(픽업 노드가 아직 남아 있다)
        handler.tick();
        assertStaysBlocked();
    }

    @Test
    void agvWhosePickupNodeIsAlreadyPassedIsNotReassigned() throws Exception {
        setUpAssignedToLost();
        report(LOST, state(TASK, "N_BF", true, false, List.of("J1"), ""));
        handler.tick();
        assertStaysBlocked();
    }

    @Test
    void unknownLastStateIsNotReassigned() throws Exception {
        setUpAssignedToLost(); // 배정 뒤 이 AGV 의 state 는 쉬는 보고뿐(주문·남은 노드 모름)
        handler.tick();
        assertStaysBlocked();
    }

    // ---- 3. 재배정 대기 시간 항목 없을 때 기본 10초 ----
    @Test
    void waitIsTenSecondsWhenTheMasterDataHasNoSuchRow() {
        assertEquals(Duration.ofSeconds(10),
                com.sfaas3.team3.fms.masterdata.adapter.MasterDataLoader.load(
                        java.nio.file.Path.of("..", "docs", "design", "master-data")).settings().reassignWait());
        assertEquals(Duration.ofSeconds(10), com.sfaas3.team3.fms.masterdata.domain.MasterData.Settings.defaults()
                .reassignWait());
    }

    @Test
    void waitIsReadFromTheMasterDataRow() throws Exception {
        java.nio.file.Path src = java.nio.file.Path.of("..", "docs", "design", "master-data");
        java.nio.file.Path dir = java.nio.file.Files.createTempDirectory("md-reassign");
        try (var files = java.nio.file.Files.list(src)) {
            for (java.nio.file.Path f : files.toList()) {
                if (java.nio.file.Files.isRegularFile(f)) {
                    java.nio.file.Files.copy(f, dir.resolve(f.getFileName()));
                }
            }
        }
        java.nio.file.Path settings = dir.resolve("settings.json");
        String text = java.nio.file.Files.readString(settings, java.nio.charset.StandardCharsets.UTF_8);
        String marker = "\"item\": \"통신 끊김 판정 시간\"";
        assertTrue(text.contains(marker));
        String row = "\"item\": \"재배정 대기 시간\"";
        String changed;
        if (text.contains(row)) { // #81 이후: 이미 있는 행의 값만 7 로 바꾼다(행을 더하면 로더가 나중 값을 읽는다)
            changed = text.replaceFirst("(" + java.util.regex.Pattern.quote(row) + ",\\s*\"value\":\\s*)\\d+", "$1" + "7");
            assertTrue(!text.equals(changed));
        } else { // 과거 형태: 행이 없으면 끼워 넣는다
            changed = text.replace(marker, row + ", \"value\": 7, \"unit\": \"초\"},\n    {" + marker);
        }
        java.nio.file.Files.writeString(settings, changed, java.nio.charset.StandardCharsets.UTF_8);
        assertEquals(Duration.ofSeconds(7),
                com.sfaas3.team3.fms.masterdata.adapter.MasterDataLoader.load(dir).settings().reassignWait());
    }

    @Test
    void defaultWaitDelaysReassignmentToFifteenSecondsInTotal() throws Exception {
        setUpAssignedToLost();
        lastStateHeadingToPickup();
        handler.tick();
        advance(14, NEW);
        assertEquals(TaskStatus.BLOCKED, task().status());
        advance(1, NEW);
        assertEquals(NEW, task().agvId());
    }

    // ---- 돌아온 AGV ----
    private void reassignedThenLostAgvReturns() throws Exception {
        setUpAssignedToLost();
        lastStateHeadingToPickup();
        handler.tick();
        advance(15, NEW);
        assertEquals(NEW, task().agvId());
        // 끊겼던 AGV 가 돌아온다: 마지막 order 의 상태 그대로 보고
        report(LOST, state(TASK, "J1", false, false, List.of("N_BF"), ""));
    }

    @Test
    void returnedAgvGetsCancelOrderFirstAndNoOtherOrder() throws Exception {
        reassignedThenLostAgvReturns();
        List<JsonNode> cancels = instantsTo(LOST);
        assertEquals(1, cancels.size());
        assertEquals("cancelOrder", cancels.get(0).get("actions").get(0).get("actionType").asString());
        assertEquals(1, ordersTo(LOST).size(), "돌아온 AGV 에는 새 order 를 보내지 않는다(처음 order 하나뿐)");
        report(LOST, state(TASK, "J1", false, false, List.of("N_BF"), "")); // 응답 전 다음 state
        assertEquals(1, instantsTo(LOST).size(), "취소 명령을 다시 보내지 않는다");
    }

    @Test
    void returnedAgvIsNotACandidateUntilCancelIsFinished() throws Exception {
        // 두 번째 차량이 있는 계획
        bus.publish(Topics.PLAN_RELEASED, "{\"msg_id\":\"m2\",\"ts\":\"2026-11-16T10:00:00+09:00\",\"plan_id\":\"PLAN-1\","
                + "\"version\":1,\"items\":[{\"seq\":1,\"spec\":\"CARGO\",\"qty\":2,\"planned_start\":null,\"priority\":0}]}");
        idle(LOST, "P1");
        idle(NEW, "P2");
        idle("AGV-B03", "P3");
        handler.onBodyRegistered("PLAN-1", 1, "V1");
        handler.onStep("V1", "BF", "ARRIVE", null);
        assertEquals(LOST, task().agvId());
        report(LOST, state(TASK, "P1", true, false, List.of("J1", "N_BF"), ""));
        handler.tick();
        aliveAdvance(15);
        assertEquals(NEW, task().agvId());
        report(LOST, state(TASK, "J1", false, false, List.of("N_BF"), ""));
        String actionId = instantsTo(LOST).get(0).get("actions").get(0).get("actionId").asString();

        // 취소가 끝나기 전: 두 번째 task 는 가장 가까운 B01 이 아니라 다른 AGV 로 간다
        handler.onBodyRegistered("PLAN-1", 1, "V2");
        handler.onStep("V2", "BF", "ARRIVE", null);
        Task second = w.board.task("PLAN-1-1-2-L1").orElseThrow();
        assertEquals(TaskStatus.ASSIGNED, second.status());
        assertEquals("AGV-B03", second.agvId());
        assertFalse(w.fleet.isQuarantined("AGV-B03"));
        assertTrue(w.fleet.isQuarantined(LOST));

        // 취소 FINISHED + 남은 경로 없음 + 적재 없음 → 다시 쉬는 AGV
        report(LOST, state(TASK, "J1", false, false, List.of(), "{\"actionId\":\"" + actionId
                + "\",\"actionType\":\"cancelOrder\",\"actionStatus\":\"FINISHED\"}"));
        assertFalse(w.fleet.isQuarantined(LOST));
        assertTrue(w.fleet.snapshot(LOST).orElseThrow().idle());
    }

    @Test
    void returnedAgvStillLoadedIsNotCountedAsIdle() throws Exception {
        reassignedThenLostAgvReturns();
        String actionId = instantsTo(LOST).get(0).get("actions").get(0).get("actionId").asString();
        report(LOST, state(TASK, "J1", false, true, List.of(), "{\"actionId\":\"" + actionId
                + "\",\"actionType\":\"cancelOrder\",\"actionStatus\":\"FINISHED\"}"));
        assertTrue(w.fleet.isQuarantined(LOST), "loads 가 남아 있으면 쉬는 AGV 로 세지 않는다");
    }

    @Test
    void reportsOfTheReturnedAgvDoNotChangeTheTask() throws Exception {
        reassignedThenLostAgvReturns();
        long rev = task().revision();
        TaskStatus status = task().status();
        report(LOST, state(TASK, "N_BF", false, false, List.of(), "")); // 옛 order 가 끝난 것처럼 보이는 보고
        report(LOST, state(TASK, "N_BF", true, true, List.of("X"), ""));
        assertEquals(NEW, task().agvId());
        assertEquals(status, task().status());
        assertEquals(rev, task().revision());
    }

    // ---- 같은 차체를 두 AGV 가 맡지 않는다 ----
    @Test
    void neverTwoAgvsHoldTheSameBody() throws Exception {
        setUpAssignedToLost();
        lastStateHeadingToPickup();
        handler.tick();
        for (int i = 0; i < 25; i++) {
            advance(1, NEW);
            long holders = w.board.tasks().stream().filter(t -> TASK.equals(t.taskId()) && t.agvId() != null).count();
            assertEquals(1, holders);
            assertFalse(w.board.busyAgvs().contains(LOST) && w.board.busyAgvs().contains(NEW),
                    "t=" + (i + 1) + " 두 AGV 가 같은 task 를 잡고 있다");
        }
        report(LOST, state(TASK, "J1", false, false, List.of("N_BF"), "")); // 복귀
        assertEquals(List.of(NEW), w.board.busyAgvs().stream().toList());
        assertEquals(1, ordersTo(NEW).size());
        assertEquals(1, ordersTo(LOST).size(), "처음 order 하나뿐");
    }

    @Test
    void agvBackBeforeTheWaitEndsKeepsItsTask() throws Exception {
        setUpAssignedToLost();
        lastStateHeadingToPickup();
        handler.tick();
        advance(8, NEW);
        assertEquals(TaskStatus.BLOCKED, task().status());
        report(LOST, state(TASK, "J1", true, false, List.of("N_BF"), "")); // 15초 전 복구
        assertEquals(LOST, task().agvId());
        assertEquals(TaskStatus.TO_PICKUP, task().status(), "기존 동작: 재개");
        for (int i = 0; i < 20; i++) { // 이후에도 계속 보고한다
            w.clock.advance(Duration.ofSeconds(1));
            idle(NEW, "P2");
            report(LOST, state(TASK, "J1", true, false, List.of("N_BF"), ""));
            handler.tick();
        }
        assertEquals(LOST, task().agvId());
        assertTrue(instantsTo(LOST).isEmpty());
    }

    void aliveAdvance(int seconds) {
        for (int i = 0; i < seconds; i++) {
            w.clock.advance(Duration.ofSeconds(1));
            idle(NEW, "P2");
            idle("AGV-B03", "P3");
            handler.tick();
        }
    }

    // ---- 취소 응답이 늦어도(10초 넘어도) 복구 불가로 두지 않는다 ----
    private String actionIdOfCancelToLost() throws Exception {
        return instantsTo(LOST).get(0).get("actions").get(0).get("actionId").asString();
    }

    private static String finished(String actionId) {
        return "{\"actionId\":\"" + actionId + "\",\"actionType\":\"cancelOrder\",\"actionStatus\":\"FINISHED\"}";
    }

    @Test
    void agvStaysExcludedWhenCancelIsNotFinishedWithinTheTimeout() throws Exception {
        reassignedThenLostAgvReturns();
        for (int i = 0; i < 20; i++) { // 10초 넘게 FINISHED 없이 state 만 온다
            w.clock.advance(Duration.ofSeconds(1));
            idle(NEW, "P2");
            report(LOST, state(TASK, "J1", true, false, List.of("N_BF"), ""));
            handler.tick();
        }
        assertTrue(w.fleet.isQuarantined(LOST), "후보 제외를 유지한다");
        assertEquals(NEW, task().agvId(), "task 는 그대로 새 AGV 가 맡는다");
        assertNull(task().blockCause());
        assertEquals(1, instantsTo(LOST).size(), "재전송하지 않는다");
        assertEquals(1, ordersTo(LOST).size(), "처음 order 하나뿐");
    }

    @Test
    void lateFinishedWithSameActionIdReturnsTheAgvToIdle() throws Exception {
        reassignedThenLostAgvReturns();
        String id = actionIdOfCancelToLost();
        for (int i = 0; i < 20; i++) {
            w.clock.advance(Duration.ofSeconds(1));
            idle(NEW, "P2");
            report(LOST, state(TASK, "J1", true, false, List.of("N_BF"), ""));
            handler.tick();
        }
        assertTrue(w.fleet.isQuarantined(LOST));
        report(LOST, state(TASK, "J1", false, false, List.of(), finished(id))); // 늦은 FINISHED
        assertFalse(w.fleet.isQuarantined(LOST));
        assertTrue(w.fleet.snapshot(LOST).orElseThrow().idle());
        assertEquals(NEW, task().agvId());
    }

    @Test
    void lateFinishedWithAnotherActionIdIsIgnored() throws Exception {
        reassignedThenLostAgvReturns();
        for (int i = 0; i < 12; i++) {
            w.clock.advance(Duration.ofSeconds(1));
            idle(NEW, "P2");
            report(LOST, state(TASK, "J1", true, false, List.of("N_BF"), ""));
            handler.tick();
        }
        report(LOST, state(TASK, "J1", false, false, List.of(), finished("cancelOrder-someone-else")));
        assertTrue(w.fleet.isQuarantined(LOST), "다른 actionId 의 FINISHED 는 무시한다");
        assertFalse(w.fleet.snapshot(LOST).orElseThrow().idle() && !w.fleet.isQuarantined(LOST));
    }
}
