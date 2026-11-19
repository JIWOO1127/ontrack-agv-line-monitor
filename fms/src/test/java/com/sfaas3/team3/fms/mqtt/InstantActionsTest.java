package com.sfaas3.team3.fms.mqtt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sfaas3.team3.fms.TestWorld;
import com.sfaas3.team3.fms.command.domain.InstantActionTracker.Command;
import com.sfaas3.team3.fms.command.domain.InstantActionTracker.Status;
import com.sfaas3.team3.fms.mqtt.FmsMqttHandler.Request;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** T3-43: instantActions(정지·재개·취소) 발행, actionId 별 추적, 결과 판정(AGV 시뮬레이터 연동 안내 기준). */
class InstantActionsTest {
    static final JsonMapper JSON = JsonMapper.builder().build();
    static final String AGV = "AGV-B01";
    static final String BODY = "PV5-261116-0001";

    TestWorld w;
    InMemoryMessageBus bus;
    FmsMqttHandler handler;
    List<Command> results;
    String taskId;

    @BeforeEach
    void setUp() throws Exception {
        w = new TestWorld();
        bus = new InMemoryMessageBus();
        handler = new FmsMqttHandler(bus, w.board, w.fleet, w.dispatcher, VdaOrderBuilder.defaults(w.clock),
                new FmsMessages(w.clock), w.cells());
        handler.start();
        results = new ArrayList<>();
        handler.onCommandResult(results::add);
        bus.publish(Topics.PLAN_RELEASED, FmsMqttHandlerTest.ONE_CAR_PLAN);
        bus.publish(Topics.agvState(AGV), state("", "P1", false, false, false, true, ""));
        bus.publish(Topics.VEHICLE_EVENT, InboundMessagesTest.registered(BODY, "PLAN-1", 1));
        bus.publish(Topics.VEHICLE_EVENT,
                InboundMessagesTest.step(UUID.randomUUID().toString(), BODY, "BF", "ARRIVE", null));
        taskId = lastTask().get("task_id").asString();
        bus.publish(Topics.agvState(AGV), state(taskId, "P1", true, false, false, false, "")); // 출발: TO_PICKUP
        assertEquals("TO_PICKUP", lastTask().get("status").asString());
    }

    // ---- 도우미 ----
    /** AGV state. routeEmpty=false 면 남은 경로가 있다. actions 는 actionStates 안쪽 JSON(쉼표로 이은 것). */
    static String state(String orderId, String node, boolean driving, boolean paused, boolean loaded,
            boolean routeEmpty, String actions) {
        return state(orderId, node, driving, paused, loaded, routeEmpty, actions, "");
    }

    static String state(String orderId, String node, boolean driving, boolean paused, boolean loaded,
            boolean routeEmpty, String actions, String errors) {
        return "{\"orderId\":\"" + orderId + "\",\"lastNodeId\":\"" + node + "\",\"driving\":" + driving
                + ",\"paused\":" + paused + ",\"loads\":" + (loaded ? "[{\"loadId\":\"" + BODY + "\"}]" : "[]")
                + ",\"batteryState\":{\"batteryCharge\":80.0},\"errors\":[" + errors + "]"
                + ",\"nodeStates\":" + (routeEmpty ? "[]" : "[{}]") + ",\"edgeStates\":" + (routeEmpty ? "[]" : "[{}]")
                + ",\"actionStates\":[" + actions + "]}";
    }

    static String action(String id, String type, String status) {
        return "{\"actionId\":\"" + id + "\",\"actionType\":\"" + type + "\",\"actionStatus\":\"" + status + "\"}";
    }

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

    List<JsonNode> instantMessages() throws Exception {
        List<JsonNode> out = new ArrayList<>();
        for (String p : bus.publishedTo(Topics.agvInstantActions(AGV))) {
            out.add(JSON.readTree(p));
        }
        return out;
    }

    void report(String json) {
        bus.publish(Topics.agvState(AGV), json);
    }

    long revisionOfTask() throws Exception {
        return lastTask().get("revision").asLong();
    }

    // ---- 정지·재개 ----
    @Test
    void pauseAndResumeAreSentAsInstantActionsWithUniqueActionIds() throws Exception {
        Request pause = handler.requestPause(AGV);
        assertTrue(pause.published());
        JsonNode m = instantMessages().get(0);
        assertEquals(AGV, m.get("serialNumber").asString());
        assertEquals("startPause", m.get("actions").get(0).get("actionType").asString(), "startPause = 정지");
        assertEquals("HARD", m.get("actions").get(0).get("blockingType").asString());
        assertEquals(pause.actionId(), m.get("actions").get(0).get("actionId").asString());

        report(state(taskId, "J1", false, true, false, false, action(pause.actionId(), "startPause", "FINISHED")));
        assertEquals(Status.SUCCEEDED, results.get(results.size() - 1).status());

        Request resume = handler.requestResume(AGV);
        assertNotEquals(pause.actionId(), resume.actionId());
        assertEquals("stopPause", instantMessages().get(1).get("actions").get(0).get("actionType").asString());
        report(state(taskId, "J1", true, false, false, false, action(resume.actionId(), "stopPause", "FINISHED")));
        assertEquals(Status.SUCCEEDED, results.get(results.size() - 1).status());
        assertEquals(2, handler.commands().size());
    }

    @Test
    void pauseConfirmationNeedsThePausedFlagToMatch() {
        Request pause = handler.requestPause(AGV);
        report(state(taskId, "J1", false, false, false, false, action(pause.actionId(), "startPause", "FINISHED")));
        Command c = results.get(results.size() - 1);
        assertEquals(Status.FAILED, c.status());
        assertEquals("PAUSE_STATE_MISMATCH", c.reason());
    }

    @Test
    void failedActionIsReported() {
        Request pause = handler.requestPause(AGV);
        report(state(taskId, "J1", true, false, false, false, action(pause.actionId(), "startPause", "FAILED")));
        assertEquals(Status.FAILED, results.get(results.size() - 1).status());
        assertEquals("ACTION_FAILED", results.get(results.size() - 1).reason());
    }

    // ---- 취소 ----
    @Test
    void cancelWaitsForRunningThenConfirmsAndBlocksTheTaskInsteadOfCompletingIt() throws Exception {
        long rev = revisionOfTask();
        Request cancel = handler.requestCancel(AGV);
        assertTrue(cancel.published());
        assertEquals("cancelOrder", instantMessages().get(0).get("actions").get(0).get("actionType").asString());

        // 간선 이동 중: RUNNING 을 보고. 취소가 끝난 것이 아니다
        report(state(taskId, "P1", true, false, false, false, action(cancel.actionId(), "cancelOrder", "RUNNING")));
        assertEquals(Status.RUNNING, results.get(results.size() - 1).status());
        assertEquals("TO_PICKUP", lastTask().get("status").asString(), "취소가 끝나기 전에는 task 가 그대로");

        // 다음 노드에서 멈추고 FINISHED. 남은 경로 없음·orderId 유지(완료와 같은 모양)
        report(state(taskId, "J1", false, false, false, true, action(cancel.actionId(), "cancelOrder", "FINISHED")));
        Command done = results.get(results.size() - 1);
        assertEquals(Status.SUCCEEDED, done.status());
        JsonNode t = lastTask();
        assertEquals("BLOCKED", t.get("status").asString());
        assertEquals("ORDER_CANCELLED", t.get("block_cause").asString());
        assertTrue(t.get("revision").asLong() > rev, "상태가 바뀌었으니 revision 이 오른다");
        for (String p : bus.publishedTo(Topics.FMS_TASK)) {
            assertFalse(p.contains("\"status\":\"COMPLETED\""), "취소를 배송 완료로 읽으면 안 된다");
        }
        // 막힌 task 는 취소 대상이 아니다(같은 order 를 두 번 취소하지 않는다)
        assertEquals(FmsMqttHandler.NO_ACTIVE_ORDER, handler.requestCancel(AGV).rejection());
    }

    @Test
    void cancelWithALoadKeepsAnExplicitCause() throws Exception {
        Request cancel = handler.requestCancel(AGV);
        report(state(taskId, "N_BF", false, false, true, true, action(cancel.actionId(), "cancelOrder", "FINISHED")));
        assertEquals(Status.SUCCEEDED, results.get(results.size() - 1).status());
        assertTrue(results.get(results.size() - 1).loaded());
        assertEquals("ORDER_CANCELLED_LOADED", lastTask().get("block_cause").asString());
    }

    @Test
    void cancelFinishedButStillMovingOrWithRemainingRouteIsNotConfirmed() throws Exception {
        Request cancel = handler.requestCancel(AGV);
        report(state(taskId, "J1", true, false, false, true, action(cancel.actionId(), "cancelOrder", "FINISHED")));
        assertEquals(Status.RUNNING, handler.commands().get(0).status(), "아직 달리는 중");
        report(state(taskId, "J1", false, false, false, false, action(cancel.actionId(), "cancelOrder", "FINISHED")));
        assertEquals(Status.RUNNING, handler.commands().get(0).status(), "남은 경로가 있음");
        assertEquals("TO_PICKUP", lastTask().get("status").asString());
    }

    @Test
    void anotherActionIdsFinishedDoesNotConfirmTheCancel() throws Exception {
        Request cancel = handler.requestCancel(AGV);
        report(state(taskId, "J1", false, false, false, true, action("old-cancel-1", "cancelOrder", "FINISHED")));
        assertEquals(Status.PENDING, handler.commands().get(0).status());
        assertEquals("TO_PICKUP", lastTask().get("status").asString());
        assertNull(results.stream().filter(c -> c.actionId().equals(cancel.actionId())).findFirst().orElse(null));
    }

    @Test
    void cancelForADifferentOrderIsAMismatch() {
        Request cancel = handler.requestCancel(AGV);
        report(state("OTHER-ORDER", "J1", false, false, false, true,
                action(cancel.actionId(), "cancelOrder", "FINISHED")));
        assertEquals(Status.FAILED, results.get(results.size() - 1).status());
        assertEquals("ORDER_MISMATCH", results.get(results.size() - 1).reason());
    }

    @Test
    void noOrderToCancelFromTheAgvFailsTheCommandAndLetsProgressContinue() throws Exception {
        Request cancel = handler.requestCancel(AGV);
        String err = "{\"errorType\":\"noOrderToCancel\",\"errorLevel\":\"WARNING\",\"errorDescription\":\"x\","
                + "\"errorReferences\":[{\"referenceKey\":\"actionId\",\"referenceValue\":\"" + cancel.actionId()
                + "\"}]}";
        report(state(taskId, "N_BF", false, false, false, false,
                action(cancel.actionId(), "cancelOrder", "FAILED"), err));
        Command c = results.get(results.size() - 1);
        assertEquals(Status.FAILED, c.status());
        assertEquals("NO_ORDER_TO_CANCEL", c.reason());
        // 실패한 취소는 order 진행을 막지 않는다: 출발지에서 멈췄으니 LOADING
        assertEquals("LOADING", lastTask().get("status").asString());
    }

    @Test
    void whileACancelIsPendingAFinishedLookingStateIsNotReadAsDelivery() throws Exception {
        handler.requestCancel(AGV);
        report(state(taskId, "N_S1", false, false, false, true, ""));
        assertEquals("TO_PICKUP", lastTask().get("status").asString());
    }

    @Test
    void whileACancelIsPendingAStopAtThePickupNodeDoesNotStartLoading() throws Exception {
        handler.requestCancel(AGV);
        report(state(taskId, "N_BF", false, false, false, false, "")); // 취소 대기 중 출발지에 선 보고
        assertEquals("TO_PICKUP", lastTask().get("status").asString());
    }

    @Test
    void aCancelThatEndsAtTheDropoffNodeIsNotADeliveryCompletion() throws Exception {
        report(state(taskId, "N_BF", false, false, false, false, ""));      // LOADING
        report(state(taskId, "N_BF", true, false, true, false, ""));        // TO_DROPOFF
        String dstNode = w.md.nodeOfStation(lastTask().get("destination").asString()).orElseThrow();
        report(state(taskId, dstNode, false, false, true, false, ""));      // UNLOADING
        assertEquals("UNLOADING", lastTask().get("status").asString());
        Request cancel = handler.requestCancel(AGV);
        // 목적 노드에서 취소가 끝났다: 완료와 같은 모양이지만 배송이 끝난 것이 아니다
        report(state(taskId, dstNode, false, false, true, true, action(cancel.actionId(), "cancelOrder", "FINISHED")));
        assertEquals("BLOCKED", lastTask().get("status").asString());
        assertEquals("ORDER_CANCELLED_LOADED", lastTask().get("block_cause").asString());
        for (String p : bus.publishedTo(Topics.FMS_TASK)) {
            assertFalse(p.contains("\"status\":\"COMPLETED\""), p);
        }
    }

    // ---- 중복·시간 초과 ----
    @Test
    void askingTwiceWhilePendingReusesTheActionIdAndSendsOnce() throws Exception {
        Request first = handler.requestCancel(AGV);
        Request second = handler.requestCancel(AGV);
        assertTrue(first.published());
        assertFalse(second.published());
        assertNull(second.rejection());
        assertEquals(first.actionId(), second.actionId());
        assertEquals(1, instantMessages().size());
    }

    @Test
    void repeatedFinishedStatesReportTheResultOnlyOnce() {
        Request pause = handler.requestPause(AGV);
        String s = state(taskId, "J1", false, true, false, false, action(pause.actionId(), "startPause", "FINISHED"));
        report(s);
        report(s);
        report(s);
        assertEquals(1, results.stream().filter(c -> c.actionId().equals(pause.actionId())).count());
    }

    @Test
    void noAnswerInTimeBecomesTimedOutAndLeavesTheTaskAlone() throws Exception {
        Request cancel = handler.requestCancel(AGV);
        long rev = revisionOfTask();
        for (int i = 0; i < 3; i++) { // AGV 는 계속 state 를 보내지만 취소 결과는 없다
            w.clock.advance(Duration.ofSeconds(4));
            report(state(taskId, "J1", true, false, false, false, ""));
            handler.tick();
        }
        Command c = results.get(results.size() - 1);
        assertEquals(Status.TIMED_OUT, c.status());
        assertEquals("NO_RESPONSE", c.reason());
        assertEquals("TO_PICKUP", lastTask().get("status").asString(), "취소 불명: task 는 그대로(재배정하지 않음)");
        assertEquals(rev, revisionOfTask());
        // 늦게 온 결과는 이미 끝난 명령을 바꾸지 않는다
        int n = results.size();
        report(state(taskId, "J1", false, false, false, true, action(cancel.actionId(), "cancelOrder", "FINISHED")));
        assertEquals(n, results.size());
        assertEquals("TO_PICKUP", lastTask().get("status").asString());
    }

    // ---- 거절 ----
    @Test
    void commandsToUnknownOfflineOrIdleAgvsAreRejectedWithoutSending() throws Exception {
        assertEquals(FmsMqttHandler.UNKNOWN_AGV, handler.requestPause("AGV-NOPE").rejection());
        assertEquals(FmsMqttHandler.UNKNOWN_AGV, handler.requestCancel(null).rejection());
        // 일하지 않는 AGV(B02)는 취소할 order 가 없다
        bus.publish(Topics.agvState("AGV-B02"), state("", "P2", false, false, false, true, ""));
        assertEquals(FmsMqttHandler.NO_ACTIVE_ORDER, handler.requestCancel("AGV-B02").rejection());
        assertEquals(0, bus.publishedTo(Topics.agvInstantActions("AGV-B02")).size());
        // 통신이 끊긴 AGV 는 결과를 받을 수 없으니 보내지 않는다
        w.clock.advance(Duration.ofSeconds(6));
        handler.tick();
        assertEquals(FmsMqttHandler.AGV_OFFLINE, handler.requestPause(AGV).rejection());
        assertEquals(0, instantMessages().size());
        assertTrue(handler.commands().isEmpty());
    }

    @Test
    void anOrderThatAlreadyEndedCannotBeCancelled() throws Exception {
        // 출발지 정지(LOADING) → 출발 → 도착지 정지(UNLOADING) → 끝(COMPLETED)
        report(state(taskId, "N_BF", false, false, false, false, ""));
        report(state(taskId, "N_BF", true, false, true, false, ""));
        String dst = lastTask().get("destination").asString();
        String dstNode = w.md.nodeOfStation(dst).orElseThrow();
        report(state(taskId, dstNode, false, false, true, false, ""));
        report(state(taskId, dstNode, false, false, false, true, ""));
        assertEquals("COMPLETED", lastTask().get("status").asString());
        Request r = handler.requestCancel(AGV);
        assertEquals(FmsMqttHandler.NO_ACTIVE_ORDER, r.rejection());
        assertEquals(0, instantMessages().size());
    }
}
