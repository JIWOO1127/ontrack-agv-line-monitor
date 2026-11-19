package com.sfaas3.team3.fms.mqtt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sfaas3.team3.fms.TestWorld;
import com.sfaas3.team3.fms.fleet.domain.FleetRegistry.AgvReport;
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
 * T3-27: 관제 요원의 수동 재배정(interface.md §3.10, 제안 상태). `fms/reassign-request` 를 받아
 * 기존 AGV 의 cancelOrder FINISHED + 적재 없음 + 빈 경로를 확인한 뒤에만 새 AGV 에 같은 orderId 로 order 를 보낸다.
 * 거절은 `fms/reassign-result`, 성공은 `fms/assignment`(MANUAL).
 */
class ManualReassignTest {
    static final JsonMapper JSON = JsonMapper.builder().build();
    static final String OLD = "AGV-B01";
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
    void report(String agv, String payload) {
        bus.publish(Topics.agvState(agv), payload);
    }

    void idle(String agv, String node) {
        report(agv, ReassignLostAgvTest.state("", node, false, false, List.of(), ""));
    }

    Task task() {
        return w.board.task(TASK).orElseThrow();
    }

    /** 차 한 대(V1)를 OLD(B01)가 맡아 픽업 노드로 가는 중(TO_PICKUP, 적재 없음). B02·B03 는 쉬고 있다. */
    void setUpAssignedToOld() {
        bus.publish(Topics.PLAN_RELEASED, FmsMqttHandlerTest.ONE_CAR_PLAN);
        idle(OLD, "P1");
        idle(NEW, "P2");
        idle("AGV-B03", "P3");
        handler.onBodyRegistered("PLAN-1", 1, "V1");
        handler.onStep("V1", "BF", "ARRIVE", null);
        assertEquals(OLD, task().agvId());
        report(OLD, ReassignLostAgvTest.state(TASK, "P1", true, false, List.of("J1", "N_BF"), ""));
        assertEquals(TaskStatus.TO_PICKUP, task().status());
    }

    String req(String msgId, String taskId, String agvId, Long revision) {
        return "{\"msg_id\":\"" + msgId + "\",\"ts\":\"2026-11-18T10:00:00+09:00\",\"task_id\":"
                + (taskId == null ? "null" : "\"" + taskId + "\"") + ",\"agv_id\":"
                + (agvId == null ? "null" : "\"" + agvId + "\"")
                + (revision == null ? "" : ",\"expected_revision\":" + revision) + ",\"requested_by\":\"20250001\"}";
    }

    void request(String msgId, String agvId) {
        bus.publish(Topics.REASSIGN_REQUEST, req(msgId, TASK, agvId, null));
    }

    List<JsonNode> published(String topic) throws Exception {
        List<JsonNode> out = new ArrayList<>();
        for (String p : bus.publishedTo(topic)) {
            out.add(JSON.readTree(p));
        }
        return out;
    }

    List<JsonNode> results() throws Exception {
        return published(Topics.FMS_REASSIGN_RESULT);
    }

    List<JsonNode> ordersTo(String agv) throws Exception {
        return published(ORDER_FILTER).stream().filter(o -> agv.equals(o.get("serialNumber").asString())).toList();
    }

    List<JsonNode> instantsTo(String agv) throws Exception {
        return published(INSTANT_FILTER).stream().filter(o -> agv.equals(o.get("serialNumber").asString())).toList();
    }

    String cancelActionIdOf(String agv) throws Exception {
        return instantsTo(agv).get(0).get("actions").get(0).get("actionId").asString();
    }

    static String finished(String actionId) {
        return "{\"actionId\":\"" + actionId + "\",\"actionType\":\"cancelOrder\",\"actionStatus\":\"FINISHED\"}";
    }

    /** 기존 AGV 가 취소를 마쳤다고 보고한다(적재 여부는 인자). */
    void cancelFinishes(boolean loaded) throws Exception {
        report(OLD, ReassignLostAgvTest.state(TASK, "J1", false, loaded, List.of(), finished(cancelActionIdOf(OLD))));
    }

    void assertRejected(int index, String msgId, String code) throws Exception {
        assertRejected(index, msgId, TASK, code);
    }

    void assertRejected(int index, String msgId, String taskId, String code) throws Exception {
        JsonNode r = results().get(index);
        assertEquals("REJECTED", r.get("result").asString());
        assertEquals(code, r.get("reject_code").asString());
        assertEquals(msgId, r.get("request_msg_id").asString());
        assertEquals(taskId, r.get("task_id").asString());
        assertTrue(r.has("msg_id") && r.has("ts") && r.has("detail"));
    }

    // ---- 정상 ----
    @Test
    void cancelsTheOldAgvFirstThenOrdersTheNewAgvWithTheSameOrderId() throws Exception {
        setUpAssignedToOld();
        long before = task().revision();

        request("r1", NEW);
        assertEquals(1, instantsTo(OLD).size(), "먼저 기존 AGV 에 cancelOrder");
        assertEquals("cancelOrder", instantsTo(OLD).get(0).get("actions").get(0).get("actionType").asString());
        assertTrue(ordersTo(NEW).isEmpty(), "취소 FINISHED 확인 전에는 새 AGV 에 order 를 보내지 않는다");
        assertTrue(results().isEmpty());

        cancelFinishes(false);

        assertEquals(NEW, task().agvId());
        assertEquals(TaskStatus.ASSIGNED, task().status());
        assertTrue(task().revision() > before);
        assertEquals(1, ordersTo(NEW).size());
        JsonNode o = ordersTo(NEW).get(0);
        assertEquals(TASK, o.get("orderId").asString(), "같은 orderId");
        assertTrue(o.get("orderUpdateId").asInt() > 0, "기존 시도(0)보다 큰 orderUpdateId");
        assertEquals(0, o.get("nodes").get(0).get("sequenceId").asInt());
        assertEquals("P2", o.get("nodes").get(0).get("nodeId").asString(), "새 AGV 의 현재 노드에서 시작");

        List<JsonNode> as = published(Topics.FMS_ASSIGNMENT);
        JsonNode a = as.get(as.size() - 1);
        assertEquals("MANUAL", a.get("reason").asString());
        assertEquals(OLD, a.get("prev_agv_id").asString());
        assertEquals(NEW, a.get("agv_id").asString());
        assertTrue(results().isEmpty(), "성공은 reassign-result 로 보내지 않는다");
        assertFalse(w.fleet.isQuarantined(OLD), "취소가 끝난 AGV 는 다시 쉬는 AGV");
        List<JsonNode> tasks = published(Topics.FMS_TASK);
        assertEquals("ASSIGNED", tasks.get(tasks.size() - 1).get("status").asString());
        assertEquals(NEW, tasks.get(tasks.size() - 1).get("agv_id").asString());
    }

    @Test
    void acceptsARequestWhoseExpectedRevisionMatches() throws Exception {
        setUpAssignedToOld();
        bus.publish(Topics.REASSIGN_REQUEST, req("r1", TASK, NEW, task().revision()));
        assertTrue(results().isEmpty());
        assertEquals(1, instantsTo(OLD).size());
    }

    @Test
    void worksWithoutExpectedRevisionAndRequestedBy() throws Exception {
        setUpAssignedToOld();
        bus.publish(Topics.REASSIGN_REQUEST,
                "{\"msg_id\":\"r1\",\"task_id\":\"" + TASK + "\",\"agv_id\":\"" + NEW + "\"}");
        assertTrue(results().isEmpty());
        assertEquals(1, instantsTo(OLD).size());
    }

    // ---- 같은 요청 두 번 ----
    @Test
    void theSameMsgIdIsProcessedOnce() throws Exception {
        setUpAssignedToOld();
        request("r1", NEW);
        request("r1", NEW);
        assertEquals(1, instantsTo(OLD).size());
        assertEquals(1, handler.duplicates());
        cancelFinishes(false);
        request("r1", NEW); // 끝난 뒤에 또 와도 다시 하지 않는다
        assertEquals(1, ordersTo(NEW).size());
        assertEquals(NEW, task().agvId());
        assertTrue(results().isEmpty());
    }

    // ---- 값이 비었거나 범위를 벗어남: 거절 코드마다 하나씩 ----
    @Test
    void unknownTaskIsRejected() throws Exception {
        setUpAssignedToOld();
        bus.publish(Topics.REASSIGN_REQUEST, req("r1", "NO-SUCH", NEW, null));
        assertRejected(0, "r1", "NO-SUCH", "TASK_NOT_FOUND");
        assertTrue(instantsTo(OLD).isEmpty());
    }

    @Test
    void finishedTaskIsNotReassignable() throws Exception {
        setUpAssignedToOld();
        w.board.fail(TASK, "test");
        request("r1", NEW);
        assertRejected(0, "r1", "TASK_NOT_REASSIGNABLE");
        assertTrue(instantsTo(OLD).isEmpty());
    }

    @Test
    void taskWithoutAnAgvIsNotReassignable() throws Exception {
        bus.publish(Topics.PLAN_RELEASED, FmsMqttHandlerTest.ONE_CAR_PLAN); // PLANNED, 아직 배정 전
        request("r1", NEW);
        assertRejected(0, "r1", "TASK_NOT_REASSIGNABLE");
    }

    @Test
    void unknownOrMissingAgvIsRejected() throws Exception {
        setUpAssignedToOld();
        request("r1", "AGV-X99");
        request("r2", null);
        request("r3", "  ");
        assertRejected(0, "r1", "AGV_NOT_FOUND");
        assertRejected(1, "r2", "AGV_NOT_FOUND");
        assertRejected(2, "r3", "AGV_NOT_FOUND");
        assertTrue(instantsTo(OLD).isEmpty());
    }

    @Test
    void staleRevisionIsRejected() throws Exception {
        setUpAssignedToOld();
        bus.publish(Topics.REASSIGN_REQUEST, req("r1", TASK, NEW, task().revision() - 1));
        assertRejected(0, "r1", "STALE_REVISION");
        assertTrue(instantsTo(OLD).isEmpty());
        assertEquals(OLD, task().agvId());
    }

    @Test
    void sameAgvIsRejected() throws Exception {
        setUpAssignedToOld();
        request("r1", OLD);
        assertRejected(0, "r1", "SAME_AGV");
        assertTrue(instantsTo(OLD).isEmpty());
    }

    @Test
    void loadedAgvIsRejectedWithoutCancelling() throws Exception {
        setUpAssignedToOld();
        report(OLD, ReassignLostAgvTest.state(TASK, "N_BF", true, true, List.of("J2"), ""));
        request("r1", NEW);
        assertRejected(0, "r1", "LOADED");
        assertTrue(instantsTo(OLD).isEmpty(), "적재 중이면 취소도 보내지 않는다");
        assertEquals(OLD, task().agvId());
    }

    @Test
    void loadsLeftAfterTheCancelRejectAndKeepTheTaskBlocked() throws Exception {
        setUpAssignedToOld();
        request("r1", NEW);
        cancelFinishes(true); // 취소는 끝났는데 loads 가 남았다
        assertRejected(0, "r1", "LOADED");
        assertTrue(ordersTo(NEW).isEmpty());
        assertEquals(OLD, task().agvId());
        assertEquals(TaskStatus.BLOCKED, task().status());
    }

    @Test
    void targetThatIsOfflineBusyOrWrongTypeIsNotAvailable() throws Exception {
        setUpAssignedToOld();
        request("r1", "AGV-P01"); // 부품 AGV 는 차체 task 를 못 맡는다
        // B03 은 다른 task 를 맡아 바쁘다
        bus.publish(Topics.PLAN_RELEASED, "{\"msg_id\":\"m2\",\"ts\":\"2026-11-16T10:00:00+09:00\",\"plan_id\":\"PLAN-2\","
                + "\"version\":1,\"items\":[{\"seq\":1,\"spec\":\"CARGO\",\"qty\":1,\"planned_start\":null,\"priority\":0}]}");
        handler.onBodyRegistered("PLAN-2", 1, "V2");
        handler.onStep("V2", "BF", "ARRIVE", null);
        String busyAgv = w.board.task("PLAN-2-1-1-L1").orElseThrow().agvId();
        request("r2", busyAgv);
        // 한 번도 보고하지 않은 AGV
        w.clock.advance(Duration.ofSeconds(1));
        request("r3", "AGV-B04");
        assertRejected(0, "r1", "AGV_NOT_AVAILABLE");
        assertRejected(1, "r2", "AGV_NOT_AVAILABLE");
        assertRejected(2, "r3", "AGV_NOT_FOUND");
        assertTrue(instantsTo(OLD).isEmpty(), "후보가 안 되면 취소도 보내지 않는다");
    }

    @Test
    void secondRequestWhileTheCancelIsPendingIsRejected() throws Exception {
        setUpAssignedToOld();
        request("r1", NEW);
        request("r2", "AGV-B03");
        assertRejected(0, "r2", "CANCEL_PENDING");
        assertEquals(1, instantsTo(OLD).size());
        cancelFinishes(false);
        assertEquals(NEW, task().agvId(), "처음 요청대로 간다");
    }

    @Test
    void cancelThatNeverFinishesRejectsAsCancelPending() throws Exception {
        setUpAssignedToOld();
        request("r1", NEW);
        for (int i = 0; i < 12; i++) { // 10초 안에 응답이 없다
            w.clock.advance(Duration.ofSeconds(1));
            idle(NEW, "P2");
            idle("AGV-B03", "P3");
            report(OLD, ReassignLostAgvTest.state(TASK, "J1", true, false, List.of("N_BF"), ""));
            handler.tick();
        }
        assertRejected(0, "r1", "CANCEL_PENDING");
        assertTrue(ordersTo(NEW).isEmpty());
        assertEquals(OLD, task().agvId());
    }

    @Test
    void malformedRequestIsCountedAndAnswersNothing() throws Exception {
        setUpAssignedToOld();
        bus.publish(Topics.REASSIGN_REQUEST, "not json");
        bus.publish(Topics.REASSIGN_REQUEST, "{\"agv_id\":\"" + NEW + "\"}"); // msg_id·task_id 없음
        bus.publish(Topics.REASSIGN_REQUEST,
                "{\"msg_id\":\"r9\",\"task_id\":\"" + TASK + "\",\"agv_id\":\"" + NEW + "\",\"expected_revision\":\"x\"}");
        assertEquals(3, handler.malformed());
        assertTrue(results().isEmpty());
        assertTrue(instantsTo(OLD).isEmpty());
    }

    // ---- 통신 끊긴 AGV 의 task (§3.9 4-1) ----
    /** B01 만 있고 다른 AGV 는 아직 안 온 채로 B01 이 끊겨 15초가 지난 상태(4-1 조건 충족, 후보 없어 BLOCKED 로 대기). */
    void lostAndWaitingForACandidate() {
        bus.publish(Topics.PLAN_RELEASED, FmsMqttHandlerTest.ONE_CAR_PLAN);
        idle(OLD, "P1");
        handler.onBodyRegistered("PLAN-1", 1, "V1");
        handler.onStep("V1", "BF", "ARRIVE", null);
        report(OLD, ReassignLostAgvTest.state(TASK, "P1", true, false, List.of("J1", "N_BF"), ""));
        for (int i = 0; i < 16; i++) {
            w.clock.advance(Duration.ofSeconds(1));
            handler.tick();
        }
        assertEquals(TaskStatus.BLOCKED, task().status());
        assertTrue(task().reassignable());
    }

    @Test
    void lostAgvTaskMeetingTheFourDashOneConditionIsReassignedAtOnce() throws Exception {
        lostAndWaitingForACandidate();
        // 후보를 fleet 에 직접 넣어 자동 배차가 먼저 가져가지 않게 한다
        w.fleet.onReport(new AgvReport("AGV-B03", "", "P3", false, 80.0, 0, true));
        request("r1", "AGV-B03");
        assertTrue(results().isEmpty());
        assertEquals("AGV-B03", task().agvId());
        assertEquals(TaskStatus.ASSIGNED, task().status());
        assertTrue(instantsTo(OLD).isEmpty(), "끊긴 AGV 에는 cancelOrder 를 보낼 수 없다");
        assertEquals(1, ordersTo("AGV-B03").size());
        List<JsonNode> as = published(Topics.FMS_ASSIGNMENT);
        assertEquals("MANUAL", as.get(as.size() - 1).get("reason").asString());
        assertEquals(OLD, as.get(as.size() - 1).get("prev_agv_id").asString());
        assertTrue(w.fleet.isQuarantined(OLD), "돌아와도 취소가 끝날 때까지 후보가 아니다");
    }

    @Test
    void lostAgvTaskOutsideTheFourDashOneConditionIsNotAvailable() throws Exception {
        bus.publish(Topics.PLAN_RELEASED, FmsMqttHandlerTest.ONE_CAR_PLAN);
        idle(OLD, "P1");
        idle(NEW, "P2");
        handler.onBodyRegistered("PLAN-1", 1, "V1");
        handler.onStep("V1", "BF", "ARRIVE", null);
        report(OLD, ReassignLostAgvTest.state(TASK, "P1", true, false, List.of("J1", "N_BF"), ""));
        for (int i = 0; i < 8; i++) { // 끊겼지만 15초 전
            w.clock.advance(Duration.ofSeconds(1));
            idle(NEW, "P2");
            handler.tick();
        }
        assertEquals(TaskStatus.BLOCKED, task().status());
        request("r1", NEW);
        assertRejected(0, "r1", "AGV_NOT_AVAILABLE");
        assertEquals(OLD, task().agvId());
    }

    @Test
    void neverReassignsToTheSameAgvTwiceInARow() throws Exception {
        setUpAssignedToOld();
        request("r1", NEW);
        cancelFinishes(false);
        assertEquals(NEW, task().agvId());
        request("r2", NEW);
        assertRejected(0, "r2", "SAME_AGV");
        assertNull(task().blockCause());
    }
}
