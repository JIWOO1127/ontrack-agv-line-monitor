package com.sfaas3.team3.fms.fleet.domain;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sfaas3.team3.fms.TestWorld.MutableClock;
import com.sfaas3.team3.fms.fleet.domain.FleetRegistry.AgvReport;
import com.sfaas3.team3.fms.fleet.domain.FleetRegistry.ConnectionState;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * T3-77: 진행 없음 판정 시계. 빈 채로(적재 없음), 서서(driving=false), 일시정지 아님, 같은 lastNodeId 인 보고가
 * stallAfter 동안 이어지면 stallDue. 조건이 하나라도 깨지거나 통신이 끊겼다 오면 처음부터 다시 잰다.
 */
class FleetRegistryStallTest {
    static final String AGV = "AGV-B01";
    MutableClock clock;
    FleetRegistry fleet;

    @BeforeEach
    void setUp() {
        clock = new MutableClock(Instant.parse("2026-11-19T01:00:00Z"));
        fleet = new FleetRegistry(clock, Duration.ofSeconds(5), Duration.ofSeconds(10), Duration.ofSeconds(20),
                List.of(AGV));
    }

    static AgvReport rep(String node, boolean driving, boolean paused, boolean loaded) {
        return new AgvReport(AGV, "T1", node, driving, 80.0, 0, false, List.of(), paused, loaded, false,
                List.of("N_BF"));
    }

    /** 1초마다 같은 보고를 seconds 번 보낸다(첫 보고는 지금 시각). */
    void reportEverySecond(int seconds, AgvReport r) {
        for (int i = 0; i < seconds; i++) {
            clock.advance(Duration.ofSeconds(1));
            fleet.onReport(r);
        }
    }

    @Test
    void dueOnlyAfterTwentySecondsStoppedAtTheSameNode() {
        fleet.onReport(rep("P1", false, false, false));
        reportEverySecond(19, rep("P1", false, false, false));
        assertFalse(fleet.stallDue(AGV), "19초는 아직");
        reportEverySecond(1, rep("P1", false, false, false));
        assertTrue(fleet.stallDue(AGV), "20초");
    }

    @Test
    void defaultIsTwentySecondsWhenNotGiven() {
        FleetRegistry f = new FleetRegistry(clock, Duration.ofSeconds(5), List.of(AGV));
        f.onReport(rep("P1", false, false, false));
        for (int i = 0; i < 19; i++) {
            clock.advance(Duration.ofSeconds(1));
            f.onReport(rep("P1", false, false, false));
        }
        assertFalse(f.stallDue(AGV));
        clock.advance(Duration.ofSeconds(1));
        f.onReport(rep("P1", false, false, false));
        assertTrue(f.stallDue(AGV));
    }

    @Test
    void anyBrokenConditionRestartsTheTimer() {
        for (AgvReport broken : List.of(rep("P1", true, false, false), rep("P1", false, true, false),
                rep("P1", false, false, true), rep("P2", false, false, false))) {
            setUp();
            fleet.onReport(rep("P1", false, false, false));
            reportEverySecond(15, rep("P1", false, false, false));
            clock.advance(Duration.ofSeconds(1));
            fleet.onReport(broken);
            reportEverySecond(15, rep(broken.lastNodeId(), false, false, false));
            assertFalse(fleet.stallDue(AGV), "조건이 깨진 뒤 다시 잰다: " + broken);
        }
    }

    @Test
    void lostLinkIsNeverDueAndTheTimerRestartsAfterItComesBack() {
        fleet.onReport(rep("P1", false, false, false));
        clock.advance(Duration.ofSeconds(25)); // 보고 없음: 끊김
        assertFalse(fleet.stallDue(AGV), "끊긴 AGV 는 진행 없음으로 보지 않는다(통신 끊김 경로가 다룬다)");
        fleet.onReport(rep("P1", false, false, false)); // 돌아온 첫 보고
        assertFalse(fleet.stallDue(AGV), "공백 앞의 시간은 세지 않는다");
        reportEverySecond(19, rep("P1", false, false, false));
        assertFalse(fleet.stallDue(AGV));
        reportEverySecond(1, rep("P1", false, false, false));
        assertTrue(fleet.stallDue(AGV));
    }

    @Test
    void offlineConnectionRestartsTheTimer() {
        fleet.onReport(rep("P1", false, false, false));
        reportEverySecond(15, rep("P1", false, false, false));
        fleet.onConnection(AGV, ConnectionState.OFFLINE);
        fleet.onConnection(AGV, ConnectionState.ONLINE);
        reportEverySecond(15, rep("P1", false, false, false));
        assertFalse(fleet.stallDue(AGV));
    }
}
