package com.sfaas3.team3.fms.mqtt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sfaas3.team3.fms.TestWorld;
import com.sfaas3.team3.fms.task.domain.Task;
import com.sfaas3.team3.fms.task.domain.TaskStatus;
import com.sfaas3.team3.fms.task.domain.TaskType;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * T3-77: 통신은 살아 있는데 픽업 전 단계에서 빈 채로 멈춘 차체 AGV 의 task 를, 취소 확인 뒤 다른 AGV 에 넘긴다.
 * 판정: ONLINE, 적재 없음, driving=false, paused=false, task ASSIGNED·TO_PICKUP(차체 운반·키트 공급), 같은 lastNodeId 로 20초(기본).
 * 취소 SUCCEEDED, 또는 FAILED(noOrderToCancel)+적재 없음+정지 → 재배정(REASSIGN_AGV_STALLED). 다른 실패·시간 초과는 재배정 안 함.
 */
class ReassignStalledAgvTest {
    static final JsonMapper JSON = JsonMapper.builder().build();
    static final String STALLED = "AGV-B01";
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
                new FmsMessages(w.clock), w.cells(),
                (zone, kit) -> KitSupplyDispatchTest.POLICIES.stream()
                        .filter(p -> p.zoneId().equals(zone) && p.kitCode().equals(kit)).findFirst());
        handler.start();
    }

    // ---- 도우미 ----
    static String state(String orderId, String node, boolean driving, boolean loaded, List<String> remaining,
            String actions) {
        return ReassignLostAgvTest.state(orderId, node, driving, loaded, remaining, actions);
    }

    void report(String agv, String payload) {
        bus.publish(Topics.agvState(agv), payload);
    }

    void idle(String agv, String node) {
        report(agv, state("", node, false, false, List.of(), ""));
    }

    /** B01 이 TASK 를 받고 BF 로 가다가 P1 에 선 보고(빈 채, 남은 경로 있음). */
    String stoppedState() {
        return state(TASK, "P1", false, false, List.of("J1", "N_BF", "J2", "N_S1"), "");
    }

    /** 1초씩 흐르게 한다. 매초 B01 은 주어진 보고, B02 는 쉬는 보고를 보내고 tick. */
    void advance(int seconds, String stalledPayload) {
        for (int i = 0; i < seconds; i++) {
            w.clock.advance(Duration.ofSeconds(1));
            if (stalledPayload != null) {
                report(STALLED, stalledPayload);
            }
            idle(NEW, "P2");
            handler.tick();
        }
    }

    /** 차 한 대가 B01 에 배정되고, B01 이 order 를 받아 P1 에 선 채로 TO_PICKUP(이 보고가 시계의 시작). */
    void assignedAndStopped() {
        bus.publish(Topics.PLAN_RELEASED, FmsMqttHandlerTest.ONE_CAR_PLAN);
        idle(STALLED, "P1");
        idle(NEW, "P2");
        handler.onBodyRegistered("PLAN-1", 1, "V1");
        handler.onStep("V1", "BF", "ARRIVE", null);
        assertEquals(STALLED, task().agvId());
        report(STALLED, stoppedState());
        assertEquals(TaskStatus.TO_PICKUP, task().status());
    }

    String cancelId() throws Exception {
        List<JsonNode> sent = instantsTo(STALLED);
        assertEquals(1, sent.size());
        JsonNode a = sent.get(0).get("actions").get(0);
        assertEquals("cancelOrder", a.get("actionType").asString());
        return a.get("actionId").asString();
    }

    static String action(String id, String status) {
        return "{\"actionId\":\"" + id + "\",\"actionType\":\"cancelOrder\",\"actionStatus\":\"" + status + "\"}";
    }

    /** 취소가 끝난 보고: 남은 경로 없음, 정지. */
    void cancelFinished(String id, boolean loaded) {
        report(STALLED, state(TASK, "P1", false, loaded, List.of(), action(id, "FINISHED")));
    }

    /** 시뮬레이터가 진행 중 order 가 없을 때 보내는 답(FAILED + errors.noOrderToCancel, simulators/agv/node.py). */
    void cancelFailedNoOrder(String id, boolean loaded, boolean driving) {
        String err = "{\"errorType\":\"noOrderToCancel\",\"errorLevel\":\"WARNING\",\"errorDescription\":\"x\","
                + "\"errorReferences\":[{\"referenceKey\":\"actionId\",\"referenceValue\":\"" + id + "\"}]}";
        report(STALLED, state(TASK, "P1", driving, loaded, List.of(), action(id, "FAILED"))
                .replace("\"errors\":[]", "\"errors\":[" + err + "]"));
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

    List<String> reasons() throws Exception {
        return published(Topics.FMS_ASSIGNMENT).stream().map(a -> a.get("reason").asString()).toList();
    }

    void assertReassignedToNew() throws Exception {
        assertEquals(NEW, task().agvId());
        assertEquals(TaskStatus.ASSIGNED, task().status());
        assertEquals(1, ordersTo(NEW).size());
        JsonNode a = published(Topics.FMS_ASSIGNMENT).getLast();
        assertEquals("REASSIGN_AGV_STALLED", a.get("reason").asString());
        assertEquals(NEW, a.get("agv_id").asString());
        assertEquals(STALLED, a.get("prev_agv_id").asString());
        assertTrue(w.fleet.isQuarantined(STALLED), "멈췄던 AGV 는 해제 전까지 후보가 아니다");
    }

    void assertNotReassigned() throws Exception {
        assertEquals(STALLED, task().agvId());
        assertTrue(ordersTo(NEW).isEmpty());
        assertFalse(reasons().contains("REASSIGN_AGV_STALLED"));
    }

    // ---- 정상 ----
    @Test
    void emptyAgvStoppedTwentySecondsIsCancelledOnceThenReassigned() throws Exception {
        assignedAndStopped();
        advance(19, stoppedState());
        assertTrue(instantsTo(STALLED).isEmpty(), "19초는 아직");

        advance(1, stoppedState());
        String id = cancelId();
        assertTrue(ordersTo(NEW).isEmpty(), "취소 확인 전에는 넘기지 않는다");

        cancelFinished(id, false);
        assertReassignedToNew();
        JsonNode o = ordersTo(NEW).get(0);
        assertEquals(TASK, o.get("orderId").asString());
        assertEquals(0, o.get("nodes").get(0).get("sequenceId").asInt(), "새 AGV 는 sequenceId 0 부터(§3.9 4번)");
        assertTrue(o.get("orderUpdateId").asInt() > 0, "기존 시도보다 큰 orderUpdateId");
    }

    @Test
    void repeatedTicksSendOneCancelAndOneReassignment() throws Exception {
        assignedAndStopped();
        advance(20, stoppedState());
        advance(5, stoppedState()); // 취소 응답 전(시간 초과 10초 전)
        String id = cancelId();
        cancelFinished(id, false);
        advance(30, state(TASK, "P1", false, false, List.of(), ""));
        assertEquals(1, instantsTo(STALLED).size());
        assertEquals(1, ordersTo(NEW).size());
        assertEquals(1, reasons().stream().filter("REASSIGN_AGV_STALLED"::equals).count());
    }

    @Test
    void timerStartsWhenTheOrderIsSentNotWhenTheAgvBecameIdle() throws Exception {
        bus.publish(Topics.PLAN_RELEASED, FmsMqttHandlerTest.ONE_CAR_PLAN);
        idle(STALLED, "P1");
        idle(NEW, "P2");
        advance(60, state("", "P1", false, false, List.of(), "")); // 60초 동안 쉬고 있었다
        handler.onBodyRegistered("PLAN-1", 1, "V1");
        handler.onStep("V1", "BF", "ARRIVE", null);
        assertEquals(STALLED, task().agvId());
        report(STALLED, stoppedState());
        advance(19, stoppedState());
        assertTrue(instantsTo(STALLED).isEmpty(), "배정 전에 쉰 시간은 세지 않는다");
        advance(1, stoppedState());
        assertEquals(1, instantsTo(STALLED).size());
    }

    // ---- 재배정 안 함 ----
    @Test
    void pausedAgvIsNotJudgedStalled() throws Exception {
        assignedAndStopped();
        advance(30, stoppedState().replaceFirst("\\{", "{\"paused\":true,"));
        assertTrue(instantsTo(STALLED).isEmpty());
        assertNotReassigned();
    }

    @Test
    void drivingAgvIsNotJudgedStalled() throws Exception {
        assignedAndStopped();
        advance(30, state(TASK, "P1", true, false, List.of("J1", "N_BF", "J2", "N_S1"), ""));
        assertTrue(instantsTo(STALLED).isEmpty());
        assertNotReassigned();
    }

    @Test
    void loadedAgvIsNotJudgedStalled() throws Exception {
        assignedAndStopped();
        advance(30, state(TASK, "P1", false, true, List.of("J1", "N_BF", "J2", "N_S1"), ""));
        assertTrue(instantsTo(STALLED).isEmpty());
        assertNotReassigned();
    }

    @Test
    void taskHeadingToDropoffIsNotTouched() throws Exception {
        assignedAndStopped();
        report(STALLED, state(TASK, "N_BF", false, false, List.of("N_BF", "J2", "N_S1"), ""));
        assertEquals(TaskStatus.LOADING, task().status());
        report(STALLED, state(TASK, "N_BF", true, true, List.of("J2", "N_S1"), ""));
        assertEquals(TaskStatus.TO_DROPOFF, task().status());
        // 싣고 가다 선 모양이지만 loads 를 빼고 보낸다: 단계 조건(ASSIGNED·TO_PICKUP)만으로도 막혀야 한다
        advance(30, state(TASK, "J2", false, false, List.of("J2", "N_S1"), ""));
        assertTrue(instantsTo(STALLED).isEmpty());
        assertNotReassigned();
    }

    @Test
    void lostLinkStaysOnTheAgvLostPathOnly() throws Exception {
        assignedAndStopped();
        advance(30, null); // B01 보고 없음: 통신 끊김
        assertTrue(instantsTo(STALLED).isEmpty(), "끊긴 AGV 에는 진행 없음 취소를 보내지 않는다");
        assertEquals(TaskStatus.BLOCKED, task().status());
        assertEquals("AGV_LOST", task().blockCause());
        assertNotReassigned(); // 마지막 state 가 정차(driving=false)라 4-1 조건 밖
    }

    @Test
    void comingBackFromALostLinkRestartsTheTimer() throws Exception {
        assignedAndStopped();
        advance(8, null); // 끊김
        advance(1, stoppedState()); // 돌아온 첫 보고: 여기서 다시 잰다
        advance(19, stoppedState()); // 다시 서 있음 19초
        assertTrue(instantsTo(STALLED).isEmpty(), "끊기기 전 시간은 세지 않는다");
        advance(1, stoppedState());
        assertEquals(1, instantsTo(STALLED).size());
    }

    @Test
    void timedOutCancelIsNotReassignedNorResent() throws Exception {
        assignedAndStopped();
        advance(20, stoppedState());
        cancelId();
        advance(40, stoppedState()); // 응답 없음: 10초 뒤 TIMED_OUT, 그 뒤에도 계속 서 있음
        assertEquals(1, instantsTo(STALLED).size(), "같은 task·AGV 에 다시 보내지 않는다(자동 재시도 없음)");
        assertNotReassigned();
        assertEquals(TaskStatus.TO_PICKUP, task().status());
    }

    @Test
    void otherFailedCancelIsNotReassignedNorResent() throws Exception {
        assignedAndStopped();
        advance(20, stoppedState());
        String id = cancelId();
        report(STALLED, state(TASK, "P1", false, false, List.of("J1", "N_BF", "J2", "N_S1"), action(id, "FAILED")));
        advance(30, stoppedState());
        assertEquals(1, instantsTo(STALLED).size());
        assertNotReassigned();
    }

    // ---- 11/18 F 모양: AGV 는 order 를 이미 끝냄, FMS 는 TO_PICKUP ----
    @Test
    void finishedOrderShapeIsReassignedWhenTheAgvAnswersNoOrderToCancel() throws Exception {
        assignedAndStopped();
        String finished = state(TASK, "P1", false, false, List.of(), ""); // routeEmpty, driving=false
        report(STALLED, finished);
        assertEquals(TaskStatus.TO_PICKUP, task().status(), "FMS 는 아직 픽업 전으로 본다");
        advance(20, finished);
        String id = cancelId();
        cancelFailedNoOrder(id, false, false);
        assertReassignedToNew();
    }

    @Test
    void noOrderToCancelAtTheDropoffNodeIsNotReassigned() throws Exception {
        assignedAndStopped();
        // AGV 는 하역 노드(N_S1)에서 order 를 끝낸 모양: 이미 배송했을 수 있다 → 사람이 확인
        String atDropoff = state(TASK, "N_S1", false, false, List.of(), "");
        report(STALLED, atDropoff);
        assertEquals(TaskStatus.TO_PICKUP, task().status());
        advance(20, atDropoff);
        String id = cancelId();
        report(STALLED, state(TASK, "N_S1", false, false, List.of(), action(id, "FAILED"))
                .replace("\"errors\":[]", "\"errors\":[{\"errorType\":\"noOrderToCancel\",\"errorLevel\":\"WARNING\","
                        + "\"errorReferences\":[{\"referenceKey\":\"actionId\",\"referenceValue\":\"" + id + "\"}]}]"));
        assertNotReassigned();
        assertEquals(TaskStatus.TO_PICKUP, task().status(), "막지도 넘기지도 않는다");
    }

    @Test
    void noOrderToCancelWithLoadsIsNotReassigned() throws Exception {
        assignedAndStopped();
        advance(20, stoppedState());
        String id = cancelId();
        cancelFailedNoOrder(id, true, false);
        assertNotReassigned();
    }

    @Test
    void noOrderToCancelWhileDrivingIsNotReassigned() throws Exception {
        assignedAndStopped();
        advance(20, stoppedState());
        String id = cancelId();
        cancelFailedNoOrder(id, false, true);
        assertNotReassigned();
    }

    // ---- 다른 취소 경로와 섞이지 않음 ----
    @Test
    void cellFaultCancelIsNotReportedAsStalled() throws Exception {
        assignedAndStopped();
        advance(19, stoppedState());
        bus.publish(Topics.equipStatus("S1-EQ1"), "{\"msg_id\":\"e" + (++n)
                + "\",\"ts\":\"2026-11-19T10:00:00+09:00\",\"equip_id\":\"S1-EQ1\",\"state\":\"FAULT\","
                + "\"current_body_no\":null}");
        String id = cancelId(); // 셀 고장 경로의 취소
        advance(3, stoppedState()); // 진행 없음 판정 시간이 지나도 취소를 더 보내지 않는다
        assertEquals(1, instantsTo(STALLED).size());

        cancelFinished(id, false);
        assertEquals(STALLED, task().agvId(), "셀 고장은 같은 AGV 의 도착지만 바꾼다");
        assertEquals("S4", task().destination());
        assertEquals(List.of("NEAREST", "REASSIGN_CELL_FAULT"), reasons());
        assertFalse(w.fleet.isQuarantined(STALLED));
    }

    /** 키트 공급 task 를 P01 에 배정하고, P01 이 키팅대(PX) 앞 N_BF 에 선 채로 TO_PICKUP 이 된 상태. 그 task 를 돌려준다. */
    Task kitAssignedAndStopped() {
        report("AGV-P01", state("", "N_BF", false, false, List.of(), ""));
        bus.publish(Topics.equipEvent("S2-EQ1"),
                KitEventHandlerTest.consumed("m1", "2026-11-19T10:00:00+09:00", "S2-EQ1", "KIT-S2", 3));
        Task kit = w.board.tasks().stream().filter(t -> t.type() == TaskType.KIT_SUPPLY).findFirst().orElseThrow();
        assertEquals("AGV-P01", kit.agvId());
        report("AGV-P01", kitStopped(kit));
        assertEquals(TaskStatus.TO_PICKUP, kit.status(), "키트 공급도 ASSIGNED → TO_PICKUP 을 거친다");
        return kit;
    }

    static String kitStopped(Task kit) {
        return state(kit.taskId(), "N_BF", false, false, List.of("PX", "PY"), "");
    }

    /** 1초씩: P01 은 선 보고, other 는 쉬는 보고(node), tick. */
    void advanceKit(int seconds, Task kit, String other, String otherNode) {
        for (int i = 0; i < seconds; i++) {
            w.clock.advance(Duration.ofSeconds(1));
            report("AGV-P01", kitStopped(kit));
            idle(other, otherNode);
            handler.tick();
        }
    }

    void kitCancelFinished(Task kit) throws Exception {
        List<JsonNode> sent = instantsTo("AGV-P01");
        assertEquals(1, sent.size());
        String id = sent.get(0).get("actions").get(0).get("actionId").asString();
        report("AGV-P01", state(kit.taskId(), "N_BF", false, false, List.of(), action(id, "FINISHED")));
    }

    @Test
    void stalledKitSupplyIsReassignedToAnotherPartsAgv() throws Exception {
        report("AGV-P02", state("", "PZ", false, false, List.of(), "")); // 키팅대에서 더 먼 부품 AGV
        Task kit = kitAssignedAndStopped();
        advanceKit(19, kit, "AGV-P02", "PZ");
        assertTrue(instantsTo("AGV-P01").isEmpty());
        advanceKit(1, kit, "AGV-P02", "PZ");
        kitCancelFinished(kit);

        assertEquals("AGV-P02", kit.agvId());
        assertEquals(TaskStatus.ASSIGNED, kit.status());
        assertEquals(1, ordersTo("AGV-P02").size());
        JsonNode a = published(Topics.FMS_ASSIGNMENT).getLast();
        assertEquals("REASSIGN_AGV_STALLED", a.get("reason").asString());
        assertEquals("AGV-P01", a.get("prev_agv_id").asString());
        assertTrue(w.fleet.isQuarantined("AGV-P01"));
    }

    @Test
    void stalledKitSupplyIsNeverGivenToABodyAgv() throws Exception {
        Task kit = kitAssignedAndStopped();
        advanceKit(20, kit, "AGV-B01", "P1"); // 쉬는 차체 AGV 만 있다
        kitCancelFinished(kit);
        advanceKit(5, kit, "AGV-B01", "P1");

        assertEquals("AGV-P01", kit.agvId(), "다른 부품 AGV 가 없으면 넘기지 않고 기다린다");
        assertEquals(TaskStatus.BLOCKED, kit.status());
        assertTrue(kit.reassignable(), "재배정 대기");
        assertTrue(ordersTo("AGV-B01").isEmpty(), "차체 AGV 에는 키트 task 를 주지 않는다");
        assertFalse(reasons().contains("REASSIGN_AGV_STALLED"));
    }

    // ---- 격리 해제 ----
    @Test
    void stalledAgvIsReleasedAfterItDrivesOnce() throws Exception {
        assignedAndStopped();
        advance(20, stoppedState());
        cancelFinished(cancelId(), false);
        assertReassignedToNew();

        advance(10, state(TASK, "P1", false, false, List.of(), "")); // 같은 자리에 쉬는 모양
        assertTrue(w.fleet.isQuarantined(STALLED), "쉬는 모양만으로는 풀지 않는다");
        report(STALLED, state(TASK, "P1", true, false, List.of(), ""));
        assertFalse(w.fleet.isQuarantined(STALLED), "driving=true 한 번이면 푼다");
    }

    @Test
    void stalledAgvIsReleasedWhenItsNodeChanges() throws Exception {
        assignedAndStopped();
        advance(20, stoppedState());
        cancelFinished(cancelId(), false);
        assertReassignedToNew();
        report(STALLED, state(TASK, "J1", false, false, List.of(), ""));
        assertFalse(w.fleet.isQuarantined(STALLED), "lastNodeId 가 바뀌면 푼다");
    }

    @Test
    void stalledAgvIsNotACandidateUntilReleased() throws Exception {
        assignedAndStopped();
        advance(20, stoppedState());
        cancelFinished(cancelId(), false);
        assertReassignedToNew();
        // 두 번째 차: B02 는 바쁘고 B01 은 격리 중 → 배정되지 않는다
        bus.publish(Topics.PLAN_RELEASED, FmsMqttHandlerTest.ONE_CAR_PLAN.replace("PLAN-1", "PLAN-2")
                .replace("CARGO", "PASSENGER")); // S2 로 가는 차(S1 예약과 섞이지 않게)
        handler.onBodyRegistered("PLAN-2", 1, "V2");
        handler.onStep("V2", "BF", "ARRIVE", null);
        advance(3, state(TASK, "P1", false, false, List.of(), ""));
        Task second = w.board.task("PLAN-2-1-1-L1").orElseThrow();
        assertEquals(TaskStatus.PLANNED, second.status());
        assertTrue(ordersTo(STALLED).size() == 1, "처음 order 하나뿐");

        report(STALLED, state(TASK, "P1", true, false, List.of(), ""));
        report(STALLED, state(TASK, "P1", false, false, List.of(), ""));
        handler.tick();
        assertEquals(STALLED, second.agvId(), "풀린 뒤에는 다시 후보");
    }

    // ---- 기준정보 (T3-104: 저장소 값 / 행 없음 기본값 / 값 바꿈 반영을 따로 확인) ----
    private static final java.nio.file.Path MASTER = java.nio.file.Path.of("..", "docs", "design", "master-data");
    private static final String STALL_ROW = "AGV 진행 없음 판정 시간";
    private static final java.util.regex.Pattern STALL_VALUE = java.util.regex.Pattern.compile(
            "(?<head>\"item\": \"" + STALL_ROW + "\",\\s*\"value\": )(?<v>\\d+)");

    /** 저장소 기준정보를 임시 폴더에 복사하고 settings.json 글을 고쳐 쓴다. 원본은 건드리지 않는다. */
    private static java.nio.file.Path masterWithSettings(java.util.function.UnaryOperator<String> edit) throws Exception {
        java.nio.file.Path dir = java.nio.file.Files.createTempDirectory("md-stall");
        try (var files = java.nio.file.Files.list(MASTER)) {
            for (java.nio.file.Path f : files.toList()) {
                if (java.nio.file.Files.isRegularFile(f)) {
                    java.nio.file.Files.copy(f, dir.resolve(f.getFileName()));
                }
            }
        }
        java.nio.file.Path settings = dir.resolve("settings.json");
        String text = java.nio.file.Files.readString(settings, java.nio.charset.StandardCharsets.UTF_8);
        String changed = edit.apply(text);
        assertTrue(!changed.equals(text), "settings.json을 실제로 고쳤다");
        java.nio.file.Files.writeString(settings, changed, java.nio.charset.StandardCharsets.UTF_8);
        return dir;
    }

    private static Duration stallAfter(java.nio.file.Path dir) throws Exception {
        return com.sfaas3.team3.fms.masterdata.adapter.MasterDataLoader.load(dir).settings().agvStallAfter();
    }

    @Test
    void repositoryMasterDataReadsTheStallTimeFromItsRow() throws Exception {
        String text = java.nio.file.Files.readString(MASTER.resolve("settings.json"),
                java.nio.charset.StandardCharsets.UTF_8);
        java.util.regex.Matcher m = STALL_VALUE.matcher(text);
        assertTrue(m.find(), "저장소 기준정보에 \"" + STALL_ROW + "\" 행이 있다(T3-75)");
        assertEquals(Duration.ofSeconds(Long.parseLong(m.group("v"))), stallAfter(MASTER), "행의 값을 그대로 쓴다");
    }

    @Test
    void stallTimeIsTwentySecondsWithoutTheRow() throws Exception {
        java.nio.file.Path dir = masterWithSettings(
                t -> t.replace("\"item\": \"" + STALL_ROW + "\"", "\"item\": \"지운 행\""));
        assertEquals(Duration.ofSeconds(20), stallAfter(dir), "행이 없으면 20초(가정)");
    }

    @Test
    void changingTheRowValueChangesTheStallTime() throws Exception {
        java.nio.file.Path dir = masterWithSettings(t -> STALL_VALUE.matcher(t).replaceFirst("${head}7"));
        assertEquals(Duration.ofSeconds(7), stallAfter(dir), "값을 바꾸면 그 값으로 판정한다");
    }
}
