package com.sfaas3.team3.fms.fleet.domain;

import static org.junit.jupiter.api.Assertions.*;

import com.sfaas3.team3.fms.TestWorld.MutableClock;
import com.sfaas3.team3.fms.fleet.domain.FleetRegistry.AgvReport;
import com.sfaas3.team3.fms.fleet.domain.FleetRegistry.AgvSnapshot;
import com.sfaas3.team3.fms.fleet.domain.FleetRegistry.ConnectionState;
import com.sfaas3.team3.fms.fleet.domain.FleetRegistry.Link;
import com.sfaas3.team3.fms.fleet.domain.FleetRegistry.LinkChange;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 통신 끊김은 Clock 주입으로 결정적으로 검증한다(계획: 5초 안 오면 끊김). */
class FleetRegistryTest {
    MutableClock clock;
    FleetRegistry fleet;

    @BeforeEach
    void setUp() {
        clock = new MutableClock(Instant.parse("2026-11-16T01:00:00Z"));
        fleet = new FleetRegistry(clock, Duration.ofSeconds(5), List.of("AGV-B01", "AGV-B02"));
    }

    static AgvReport rep(String id, String node, boolean driving, int errors) {
        return new AgvReport(id, null, node, driving, 77.0, errors, false);
    }

    @Test
    void neverReportedAgvIsNeverSeenAndNotIdle() {
        AgvSnapshot s = fleet.snapshot("AGV-B01").orElseThrow();
        assertEquals(Link.NEVER_SEEN, s.link());
        assertFalse(s.idle());
        assertNull(s.lastNodeId());
        assertTrue(fleet.snapshot("GHOST").isEmpty());
    }

    @Test
    void reportMakesTheAgvOnlineWithItsPositionBatteryAndIdleState() {
        assertTrue(fleet.onReport(rep("AGV-B01", "P1", false, 0)));
        AgvSnapshot s = fleet.snapshot("AGV-B01").orElseThrow();
        assertEquals(Link.ONLINE, s.link());
        assertEquals("P1", s.lastNodeId());
        assertEquals(77.0, s.batteryPct());
        assertTrue(s.idle());
    }

    @Test
    void goesLostOnlyAfterMoreThanFiveSeconds() {
        fleet.onReport(rep("AGV-B01", "P1", false, 0));
        clock.advance(Duration.ofSeconds(5));
        assertEquals(Link.ONLINE, fleet.snapshot("AGV-B01").orElseThrow().link(), "정확히 5초는 아직 정상(5초 안에 온 것)");
        clock.advance(Duration.ofMillis(1));
        AgvSnapshot lost = fleet.snapshot("AGV-B01").orElseThrow();
        assertEquals(Link.LOST, lost.link());
        assertFalse(lost.idle(), "끊긴 AGV 는 쉬는 AGV 가 아니다");
        fleet.onReport(rep("AGV-B01", "P1", false, 0));
        assertEquals(Link.ONLINE, fleet.snapshot("AGV-B01").orElseThrow().link(), "새 state 로 복구");
    }

    @Test
    void connectionOfflineOrBrokenIsLostImmediately() {
        fleet.onReport(rep("AGV-B01", "P1", false, 0));
        fleet.onReport(rep("AGV-B02", "P2", false, 0));
        fleet.onConnection("AGV-B01", ConnectionState.OFFLINE);
        fleet.onConnection("AGV-B02", ConnectionState.CONNECTIONBROKEN);
        assertEquals(Link.LOST, fleet.snapshot("AGV-B01").orElseThrow().link());
        assertEquals(Link.LOST, fleet.snapshot("AGV-B02").orElseThrow().link());
        fleet.onConnection("AGV-B01", ConnectionState.ONLINE);
        assertEquals(Link.ONLINE, fleet.snapshot("AGV-B01").orElseThrow().link(), "ONLINE 으로 돌아오고 state 도 신선하면 정상");
    }

    @Test
    void connectionOnlineDoesNotHideStaleState() {
        fleet.onReport(rep("AGV-B01", "P1", false, 0));
        fleet.onConnection("AGV-B01", ConnectionState.ONLINE);
        clock.advance(Duration.ofSeconds(6));
        assertEquals(Link.LOST, fleet.snapshot("AGV-B01").orElseThrow().link());
    }

    @Test
    void connectionOnlineAloneDoesNotGivePosition() {
        fleet.onConnection("AGV-B01", ConnectionState.ONLINE);
        assertEquals(Link.NEVER_SEEN, fleet.snapshot("AGV-B01").orElseThrow().link());
        assertFalse(fleet.snapshot("AGV-B01").orElseThrow().idle());
    }

    @Test
    void idleRequiresStoppedNoErrorsAndAKnownPosition() {
        fleet.onReport(rep("AGV-B01", "P1", true, 0));
        assertFalse(fleet.snapshot("AGV-B01").orElseThrow().idle(), "주행 중");
        fleet.onReport(rep("AGV-B01", "P1", false, 2));
        assertFalse(fleet.snapshot("AGV-B01").orElseThrow().idle(), "오류 있음");
        fleet.onReport(rep("AGV-B01", null, false, 0));
        assertFalse(fleet.snapshot("AGV-B01").orElseThrow().idle(), "위치 모름");
        fleet.onReport(rep("AGV-B01", "P1", false, 0));
        assertTrue(fleet.snapshot("AGV-B01").orElseThrow().idle());
    }

    @Test
    void unknownAgvReportsAreIgnored() {
        assertFalse(fleet.onReport(rep("AGV-X", "P1", false, 0)));
        assertFalse(fleet.onConnection("AGV-X", ConnectionState.ONLINE));
        assertEquals(2, fleet.snapshots().size());
    }

    @Test
    void sweepReportsEachTransitionOnce() {
        assertTrue(fleet.sweep().isEmpty(), "NEVER_SEEN 그대로");
        fleet.onReport(rep("AGV-B01", "P1", false, 0));
        List<LinkChange> c1 = fleet.sweep();
        assertEquals(1, c1.size());
        assertEquals(Link.NEVER_SEEN, c1.get(0).from());
        assertEquals(Link.ONLINE, c1.get(0).to());
        assertTrue(fleet.sweep().isEmpty());

        clock.advance(Duration.ofSeconds(6));
        List<LinkChange> c2 = fleet.sweep();
        assertEquals(1, c2.size());
        assertEquals("AGV-B01", c2.get(0).agvId());
        assertEquals(Link.LOST, c2.get(0).to());
        assertTrue(fleet.sweep().isEmpty());
    }
}
