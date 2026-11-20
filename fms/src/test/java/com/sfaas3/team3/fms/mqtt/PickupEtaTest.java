package com.sfaas3.team3.fms.mqtt;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
 * T3-86: fms/task 의 pickup_eta_s(싣고 TO_DROPOFF 로 바뀔 때까지 남은 초). 빈 차 7 m ÷ 1.2 = 5.83 → 6 + 적재 5 = 11.
 * eta_s 의 동작은 그대로여야 한다(회귀).
 */
class PickupEtaTest {
    static final JsonMapper JSON = JsonMapper.builder().build();
    static final String AGV = "AGV-B01";
    static final String TASK = "PLAN-1-1-1-L1";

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

    void report(String agv, String payload) {
        bus.publish(Topics.agvState(agv), payload);
    }

    void idle(String agv, String node) {
        report(agv, ReassignLostAgvTest.state("", node, false, false, List.of(), ""));
    }

    void assigned() {
        bus.publish(Topics.PLAN_RELEASED, FmsMqttHandlerTest.ONE_CAR_PLAN);
        idle(AGV, "P1");
        idle("AGV-B02", "P2");
        handler.onBodyRegistered("PLAN-1", 1, "V1");
        handler.onStep("V1", "BF", "ARRIVE", null);
        assertEquals(AGV, task().agvId());
    }

    void toPickup() {
        assigned();
        report(AGV, CellFaultReassignTest.st(TASK, "P1", 0, true, false, List.of("J1", "N_BF", "J2", "N_S1"), ""));
        assertEquals(TaskStatus.TO_PICKUP, task().status());
    }

    void atPickup() {
        report(AGV, CellFaultReassignTest.st(TASK, "N_BF", 4, false, false, List.of("N_BF", "J2", "N_S1"), ""));
    }

    void loading() {
        toPickup();
        atPickup();
        assertEquals(TaskStatus.LOADING, task().status());
    }

    void toDropoff() {
        loading();
        report(AGV, CellFaultReassignTest.st(TASK, "N_BF", 4, true, true, List.of("J2", "N_S1"), ""));
        assertEquals(TaskStatus.TO_DROPOFF, task().status());
    }

    Task task() {
        return w.board.task(TASK).orElseThrow();
    }

    List<JsonNode> taskMsgs(String taskId) throws Exception {
        List<JsonNode> out = new ArrayList<>();
        for (String p : bus.publishedTo(Topics.FMS_TASK)) {
            JsonNode j = JSON.readTree(p);
            if (j.get("task_id").asString().equals(taskId)) {
                out.add(j);
            }
        }
        return out;
    }

    JsonNode last() throws Exception {
        List<JsonNode> m = taskMsgs(TASK);
        return m.get(m.size() - 1);
    }

    @Test
    void assignedCarriesDistanceToPickupPlusLoadingTime() throws Exception {
        assigned();
        assertEquals("ASSIGNED", last().get("status").asString());
        assertEquals(11, last().get("pickup_eta_s").asInt());
        assertEquals(26, last().get("eta_s").asInt(), "eta_s 는 그대로");
    }

    @Test
    void firstMessageAfterAssignmentHasValueEvenIfTheHandlerNeverSawTheAgvNode() throws Exception {
        w.idleAt(AGV, "P1"); // 핸들러를 거치지 않아 lastNodeByAgv 가 비어 있다
        w.idleAt("AGV-B02", "P2");
        bus.publish(Topics.PLAN_RELEASED, FmsMqttHandlerTest.ONE_CAR_PLAN);
        handler.onBodyRegistered("PLAN-1", 1, "V1");
        handler.onStep("V1", "BF", "ARRIVE", null);
        assertEquals("ASSIGNED", last().get("status").asString());
        assertEquals(11, last().get("pickup_eta_s").asInt(), "위치를 몰라도 배정 시점 값");
    }

    @Test
    void toPickupKeepsTheLoadingTimeIncluded() throws Exception {
        toPickup();
        assertEquals(11, last().get("pickup_eta_s").asInt());
        assertEquals(26, last().get("eta_s").asInt());
    }

    @Test
    void loadingStartsAtFiveAndRecordsWhenItStarted() throws Exception {
        loading();
        assertEquals(5, last().get("pickup_eta_s").asInt());
        assertEquals(20, last().get("eta_s").asInt());
        assertEquals(w.clock.instant(), task().loadingStartedAt());
    }

    @Test
    void loadingStopsAtZeroWithoutBecomingPickedUp() throws Exception {
        loading();
        w.clock.advance(Duration.ofSeconds(3));
        atPickup();
        assertEquals(5, last().get("pickup_eta_s").asInt(), "5초 미만 차이라 다시 내보내지 않는다");

        w.clock.advance(Duration.ofSeconds(60)); // 0 하한. eta_s 는 그대로(20)라 pickup_eta_s 변화만으로 재발행
        int before = taskMsgs(TASK).size();
        atPickup();
        assertEquals(before + 1, taskMsgs(TASK).size());
        assertEquals(0, last().get("pickup_eta_s").asInt());
        assertEquals("LOADING", last().get("status").asString(), "0초여도 픽업 완료가 아니다");
        assertEquals(20, last().get("eta_s").asInt());
    }

    @Test
    void sameReportTwiceDoesNotRepublish() throws Exception {
        loading();
        int before = taskMsgs(TASK).size();
        atPickup();
        assertEquals(before, taskMsgs(TASK).size());
    }

    @Test
    void nullAfterPickupAndWhilePlanned() throws Exception {
        toDropoff();
        assertEquals("TO_DROPOFF", last().get("status").asString());
        assertTrue(last().get("pickup_eta_s").isNull());
        assertEquals(20, last().get("eta_s").asInt());
        for (JsonNode m : taskMsgs("PLAN-1-1-1-L2")) {
            assertTrue(m.get("pickup_eta_s").isNull(), "PLANNED: " + m);
        }
    }

    @Test
    void completedHasNullPickupEtaWhileEtaIsStillZero() throws Exception {
        toDropoff();
        report(AGV, CellFaultReassignTest.st(TASK, "N_S1", 8, false, false, List.of(), ""));
        assertEquals(TaskStatus.COMPLETED, task().status());
        assertTrue(last().get("pickup_eta_s").isNull());
        assertEquals(0, last().get("eta_s").asInt(), "eta_s 종료 동작은 그대로");
        for (JsonNode m : taskMsgs(TASK)) {
            if (!m.get("status").asString().equals("ASSIGNED") && !m.get("status").asString().equals("TO_PICKUP")
                    && !m.get("status").asString().equals("LOADING")) {
                assertTrue(m.get("pickup_eta_s").isNull(), m.toString());
            }
        }
    }

    @Test
    void pausedAgvHasNullPickupEta() throws Exception {
        toPickup();
        // 일시정지 상태로 출발지에 서서 LOADING 이 되는 보고: 상태가 바뀌어 발행되지만 pickup_eta_s 는 null
        report(AGV, CellFaultReassignTest.st(TASK, "N_BF", 4, false, false, List.of("N_BF", "J2", "N_S1"), "")
                .replace("{\"lastNodeSequenceId\"", "{\"paused\":true,\"lastNodeSequenceId\""));
        assertEquals("LOADING", last().get("status").asString());
        assertTrue(last().get("pickup_eta_s").isNull(), last().toString());
        assertEquals(20, last().get("eta_s").asInt());
    }

    @Test
    void blockedByLostLinkIsNullButEtaKeepsTheLastValue() throws Exception {
        toPickup();
        handler.tick();
        for (int i = 0; i < 6; i++) {
            w.clock.advance(Duration.ofSeconds(1));
            idle("AGV-B02", "P2");
            handler.tick();
        }
        assertEquals(TaskStatus.BLOCKED, task().status());
        assertEquals("BLOCKED", last().get("status").asString());
        assertTrue(last().get("pickup_eta_s").isNull());
        assertEquals(26, last().get("eta_s").asInt(), "eta_s 는 마지막 값을 유지");
    }

    @Test
    void autoReassignGivesNewAgvNewValueAndHigherRevision() throws Exception {
        toPickup();
        handler.tick();
        long before = last().get("revision").asLong();
        for (int i = 0; i < 15; i++) {
            w.clock.advance(Duration.ofSeconds(1));
            idle("AGV-B02", "P2");
            handler.tick();
        }
        assertEquals("AGV-B02", task().agvId());
        JsonNode m = last();
        assertEquals("ASSIGNED", m.get("status").asString());
        assertEquals("AGV-B02", m.get("agv_id").asString());
        assertTrue(m.get("pickup_eta_s").isInt(), m.toString());
        assertTrue(m.get("pickup_eta_s").asInt() >= 5, "적재 5초 포함");
        assertTrue(m.get("revision").asLong() > before);
    }

    // ---- 셀 고장 이동 ----
    void equip(String state) {
        bus.publish(Topics.equipStatus("S1-EQ1"), "{\"msg_id\":\"e" + (++n) + "\",\"ts\":\"2026-11-18T10:00:00+09:00\","
                + "\"equip_id\":\"S1-EQ1\",\"state\":\"" + state + "\",\"current_body_no\":null}");
    }

    void cancelFinishes(String node, int seq, boolean loaded) throws Exception {
        String ip = "uagv/v2/ontrack/+/instantActions";
        String id = JSON.readTree(bus.publishedTo(ip).get(0)).get("actions").get(0).get("actionId").asString();
        report(AGV, CellFaultReassignTest.st(TASK, node, seq, false, loaded, List.of(), "{\"actionId\":\"" + id
                + "\",\"actionType\":\"cancelOrder\",\"actionStatus\":\"FINISHED\"}"));
    }

    @Test
    void cellRedirectBeforeLoadingRecomputesPickupEtaThroughPickup() throws Exception {
        toPickup();
        long before = last().get("revision").asLong();
        equip("FAULT");
        cancelFinishes("J1", 2, false);
        assertEquals("S4", task().destination());
        JsonNode m = last();
        assertTrue(m.get("pickup_eta_s").isInt(), "싣기 전: 경로가 픽업을 다시 거친다 " + m);
        assertTrue(m.get("pickup_eta_s").asInt() >= 5);
        assertTrue(m.get("revision").asLong() > before);
    }

    @Test
    void cellRedirectWhileLoadedHasNullPickupEta() throws Exception {
        toDropoff();
        equip("FAULT");
        cancelFinishes("J2", 6, true);
        assertEquals("S4", task().destination());
        JsonNode m = last();
        assertEquals("TO_DROPOFF", m.get("status").asString());
        assertTrue(m.get("pickup_eta_s").isNull(), m.toString());
    }
}
