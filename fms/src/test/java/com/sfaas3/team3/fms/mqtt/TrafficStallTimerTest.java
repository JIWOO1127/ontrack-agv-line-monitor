package com.sfaas3.team3.fms.mqtt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sfaas3.team3.fms.task.domain.TaskStatus;
import com.sfaas3.team3.fms.traffic.domain.TrafficManager;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * T3-103: 점유 대기(BLOCKED) 동안은 진행 없음 취소 대상이 아니다. 허가(update order)나 대기 해제로 task 가 원래 단계로
 * 돌아오는 순간부터 진행 없음(20초, 기본)을 다시 잰다. 대기 시간을 진행 없음으로 세지 않기 위해서다.
 * 대기가 없을 때와 점유 꺼짐일 때는 지금처럼 20초에 cancelOrder 가 나간다.
 */
class TrafficStallTimerTest {
    static final String INSTANT_FILTER = "uagv/v2/ontrack/+/instantActions";
    static final String B01 = TrafficHandlerTest.B01;
    static final String BLOCKER = TrafficHandlerTest.BLOCKER;
    static final String TASK = TrafficHandlerTest.TASK;

    TrafficHandlerTest t;

    @BeforeEach
    void setUp() {
        t = new TrafficHandlerTest();
        t.setUp();
    }

    // ---- 도우미 ----
    /** B01 이 task 를 가진 채 P1 에 빈 채로 서 있는 보고(아직 출발 전). */
    void b01Standing() {
        t.bus.publish(Topics.agvState(B01),
                ReassignLostAgvTest.state(TASK, "P1", false, false, List.of("J1", "N_BF", "J2", "N_S1"), ""));
    }

    /** 1초씩 흐르게 한다. 매초 B01 은 서 있는 보고, B02 는 쉬는 보고, 막는 AGV 는 blockerAt 에 쉬는 보고 후 tick. */
    void advance(int seconds, String blockerAt) {
        for (int i = 0; i < seconds; i++) {
            t.w.clock.advance(Duration.ofSeconds(1));
            b01Standing();
            t.idle("AGV-B02", "P2");
            if (blockerAt != null) {
                t.idle(BLOCKER, blockerAt);
            }
            t.handler.tick();
        }
    }

    int cancelsToB01() throws Exception {
        int n = 0;
        for (String p : t.bus.publishedTo(INSTANT_FILTER)) {
            JsonNode o = TrafficHandlerTest.JSON.readTree(p);
            if (!B01.equals(o.get("serialNumber").asString())) {
                continue;
            }
            for (JsonNode a : o.get("actions")) {
                n += "cancelOrder".equals(a.get("actionType").asString()) ? 1 : 0;
            }
        }
        return n;
    }

    /** 점유 켬(실제 점유 관리자), 쉬는 AGV 가 J1 을 막아 B01 이 P1 에서 25초 기다린 상태(BLOCKED)까지. */
    void waitedTwentyFiveSecondsAtAnOccupiedJunction() throws Exception {
        t.trafficOn(2, Duration.ofSeconds(3));
        t.idle(BLOCKER, "J1");
        t.assignToB01();
        b01Standing();
        advance(25, "J1");
        assertEquals(TaskStatus.BLOCKED, t.task().status());
        assertEquals(FmsMqttHandler.INTERSECTION_OCCUPIED, t.task().blockCause());
        assertEquals(0, cancelsToB01(), "대기(BLOCKED) 중에는 진행 없음 취소 대상이 아니다");
    }

    // ---- 허가·재개 뒤에는 처음부터 다시 잰다 ----
    @Test
    void aGrantAfterALongWaitDoesNotTriggerAStallCancelBeforeTheAgvCanMove() throws Exception {
        waitedTwentyFiveSecondsAtAnOccupiedJunction();

        t.idle(BLOCKER, "P3"); // 막던 AGV 가 비킨다 → 허가(update order) + 재개
        assertEquals(TaskStatus.TO_PICKUP, t.task().status());
        assertEquals(2, t.orders(B01).size(), "더 확정한 update order");

        t.handler.tick(); // 그 순간의 판정
        assertEquals(0, cancelsToB01(), "기다린 25초를 진행 없음으로 세면 안 된다");
        advance(5, "P3"); // 시뮬레이터가 아직 출발 보고를 못 한 몇 초
        assertEquals(0, cancelsToB01());
    }

    @Test
    void afterTheGrantAnAgvThatStillDoesNotMoveIsCancelledTwentySecondsLater() throws Exception {
        waitedTwentyFiveSecondsAtAnOccupiedJunction();
        t.idle(BLOCKER, "P3");
        assertEquals(TaskStatus.TO_PICKUP, t.task().status());

        advance(19, "P3");
        assertEquals(0, cancelsToB01(), "허가 뒤 19초는 아직");
        advance(1, "P3");
        assertEquals(1, cancelsToB01(), "허가 시각부터 20초면 지금처럼 취소한다");
    }

    @Test
    void aWaitThatEndsWithoutAGrantAlsoRestartsTheStallTimer() throws Exception {
        Waits fake = new Waits();
        t.handler.setTraffic(fake);
        t.assignToB01();
        b01Standing();
        fake.waiting = List.of(new TrafficManager.Waiting(B01, TASK, TrafficManager.WaitReason.NODE_HELD, "P1",
                Set.of(BLOCKER), t.w.clock.instant()));
        advance(25, null);
        assertEquals(TaskStatus.BLOCKED, t.task().status());
        assertEquals(0, cancelsToB01());

        fake.waiting = List.of(); // 허가(update order) 없이 대기만 풀린다
        t.handler.tick();         // 이 판정 끝에서 재개
        assertEquals(TaskStatus.TO_PICKUP, t.task().status());
        t.handler.tick();         // 재개 직후의 판정
        assertEquals(0, cancelsToB01(), "재개 경로만으로도 다시 재야 한다");
        advance(5, null);
        assertEquals(0, cancelsToB01());
    }

    // ---- 회귀: 대기 없음·점유 꺼짐은 지금과 같다 ----
    @Test
    void withTrafficOnButNoWaitAStandingAgvIsStillCancelledAtTwentySeconds() throws Exception {
        t.trafficOn(2, Duration.ofSeconds(3));
        t.assignToB01();
        b01Standing();
        advance(19, null);
        assertEquals(0, cancelsToB01(), "19초는 아직");
        advance(1, null);
        assertEquals(1, cancelsToB01());
    }

    @Test
    void withTrafficOffAStandingAgvIsStillCancelledAtTwentySeconds() throws Exception {
        t.assignToB01();
        b01Standing();
        advance(19, null);
        assertEquals(0, cancelsToB01(), "19초는 아직");
        advance(1, null);
        assertEquals(1, cancelsToB01());
    }

    /** 경로 전체를 허가하고, 기다림 목록만 시험이 정한다(허가 갱신은 없다: 재개 경로만 따로 본다). */
    static final class Waits implements TrafficManager {
        List<Waiting> waiting = new ArrayList<>();

        @Override
        public Grant request(String agvId, String orderKey, List<String> path) {
            return new Grant(agvId, orderKey, path.size(), true);
        }

        @Override
        public List<Grant> onReport(String agvId, String lastNodeId) {
            return List.of();
        }

        @Override
        public List<Grant> release(String agvId) {
            return List.of();
        }

        @Override
        public List<Grant> tick() {
            return List.of();
        }

        @Override
        public List<Waiting> waiting() {
            return waiting;
        }

        @Override
        public List<Waiting> reportableWaiting() {
            return waiting;
        }
    }
}
