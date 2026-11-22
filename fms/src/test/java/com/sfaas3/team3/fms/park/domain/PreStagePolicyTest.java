package com.sfaas3.team3.fms.park.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sfaas3.team3.fms.masterdata.domain.MasterData.AgvType;
import com.sfaas3.team3.fms.park.domain.PreStagePolicy.Candidate;
import com.sfaas3.team3.fms.park.domain.PreStagePolicy.Released;
import com.sfaas3.team3.fms.park.domain.PreStagePolicy.Send;
import com.sfaas3.team3.fms.park.domain.PreStagePolicy.Settings;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;

/**
 * T3-ZZZ: 셀 작업이 끝나기 직전에 쉬는 차체 AGV 를 그 셀 도킹으로 미리 보낼 "때와 AGV"를 정한다.
 * 속도 1 m/s 로 두어 거리(m) = 이동 시간(초)으로 읽는다. 사이클 S1 240, S2 220, S3 600초.
 */
class PreStagePolicyTest {
    static final Instant T0 = Instant.parse("2026-11-22T01:00:00Z");
    static final Settings ON = new Settings(true, Duration.ofSeconds(10), Duration.ofSeconds(60));
    static final Predicate<String> NOT_READY = vehicle -> false;
    static final Predicate<String> DOCK_FREE = cell -> false;

    PreStagePolicy p = policy(ON);

    static PreStagePolicy policy(Settings s) {
        return new PreStagePolicy(s, 1.0,
                Map.of("S1", Duration.ofSeconds(240), "S2", Duration.ofSeconds(220), "S3", Duration.ofSeconds(600)),
                Map.of("CARGO", "S2", "PASSENGER", "S1"),
                Map.of("AGV-B01", AgvType.BODY, "AGV-B02", AgvType.BODY, "AGV-B03", AgvType.BODY,
                        "AGV-P01", AgvType.PARTS));
    }

    static Instant at(int seconds) {
        return T0.plusSeconds(seconds);
    }

    static Candidate c(String agv, double meters) {
        return new Candidate(agv, meters);
    }

    List<Send> decide(int second, Map<String, List<Candidate>> candidates) {
        return p.decide(at(second), NOT_READY, DOCK_FREE, cell -> candidates.getOrDefault(cell, List.of()));
    }

    /** S2 에 차 V1(CARGO)이 T0 에 들어가 일을 시작했다. 예상 끝 = 220초. */
    void startS2() {
        assertTrue(p.onStart("S2", "V1", "CARGO", T0));
    }

    /** S2 에 B01(이동 30초)을 180초에 보냈다. */
    void sentB01ToS2() {
        startS2();
        Send s = decide(180, Map.of("S2", List.of(c("AGV-B01", 30)))).get(0);
        p.sent(s.cellId(), s.agvId(), "PARK-STAGE-S2-AGV-B01-1", s.travel(), at(180));
    }

    // ---- 1. 보내는 시점 = 예상 끝 − 이동 시간 − 여유 ----
    @Test
    void sendsWhenNowReachesExpectedEndMinusTravelMinusMargin() {
        startS2();
        Map<String, List<Candidate>> cands = Map.of("S2", List.of(c("AGV-B01", 30)));
        assertEquals(List.of(), decide(179, cands), "220 − 30 − 10 = 180 보다 이르면 보내지 않는다");
        assertEquals(List.of(new Send("S2", "AGV-B01", Duration.ofSeconds(30))), decide(180, cands));
    }

    @Test
    void travelTimeIsDistanceOverSpeedRoundedUp() {
        startS2();
        // 30.2 m ÷ 1 m/s → 31초(올림). 220 − 31 − 10 = 179
        Map<String, List<Candidate>> cands = Map.of("S2", List.of(c("AGV-B01", 30.2)));
        assertEquals(List.of(), decide(178, cands));
        assertEquals(Duration.ofSeconds(31), decide(179, cands).get(0).travel());
    }

    @Test
    void picksTheAgvThatReachesTheDockFirstAndUsesItsTravelTime() {
        startS2();
        Map<String, List<Candidate>> cands = Map.of("S2", List.of(c("AGV-B01", 50), c("AGV-B02", 30)));
        assertEquals(List.of(), decide(160, cands), "B01 기준(160)이 아니라 가장 빠른 B02 기준(180)으로 정한다");
        assertEquals(List.of(), decide(179, cands));
        assertEquals("AGV-B02", decide(180, cands).get(0).agvId());
    }

    @Test
    void equalTravelTimesPickTheSmallerAgvId() {
        startS2();
        Map<String, List<Candidate>> cands = Map.of("S2", List.of(c("AGV-B03", 30), c("AGV-B02", 30)));
        assertEquals("AGV-B02", decide(180, cands).get(0).agvId());
    }

    // ---- 2. 도킹이 차 있으면 보내지 않는다 ----
    @Test
    void noSendWhenTheDockIsOccupied() {
        startS2();
        List<Send> out = p.decide(at(200), NOT_READY, cell -> cell.equals("S2"),
                cell -> List.of(c("AGV-B01", 30)));
        assertEquals(List.of(), out);
    }

    // ---- 3. 쉬는 AGV 가 없으면 보내지 않는다 ----
    @Test
    void noSendWithoutAnIdleAgv() {
        startS2();
        assertEquals(List.of(), decide(200, Map.of()));
    }

    @Test
    void partsAgvsAreNeverChosen() {
        startS2();
        assertEquals(List.of(), decide(200, Map.of("S2", List.of(c("AGV-P01", 1)))));
        assertEquals(List.of(), decide(200, Map.of("S2", List.of(c("AGV-X99", 1)))), "모르는 AGV 도 고르지 않는다");
    }

    // ---- 4. 사이클을 모르면 보내지 않는다 ----
    @Test
    void noSendWhenTheCycleIsUnknown() {
        // S4 는 셀 사이클이 없고(사양별 셀과 같음), WAV 는 기본 셀을 모른다 → 사이클 모름
        assertTrue(p.onStart("S4", "V9", "WAV", T0));
        assertEquals(Optional.empty(), p.expectedEnd("S4"));
        assertEquals(List.of(), decide(10_000, Map.of("S4", List.of(c("AGV-B01", 1)))));
    }

    @Test
    void s4UsesTheCycleOfTheSpecDefaultCell() {
        assertTrue(p.onStart("S4", "V2", "CARGO", T0)); // CARGO 기본 셀 S2 → 220초
        assertEquals(Optional.of(at(220)), p.expectedEnd("S4"));
        Map<String, List<Candidate>> cands = Map.of("S4", List.of(c("AGV-B01", 30)));
        assertEquals(List.of(), decide(179, cands));
        assertEquals("S4", decide(180, cands).get(0).cellId());
    }

    // ---- 5. 한 셀에 두 대를 보내지 않는다 ----
    @Test
    void neverSendsASecondAgvToTheSameCell() {
        sentB01ToS2();
        assertTrue(p.isStaged("AGV-B01"));
        assertEquals(Optional.of("AGV-B01"), p.stagedAgvOf("S2"));
        assertEquals(List.of(), decide(200, Map.of("S2", List.of(c("AGV-B02", 5)))));
    }

    @Test
    void oneAgvIsNotGivenToTwoCellsInTheSameRound() {
        startS2();
        assertTrue(p.onStart("S1", "V2", "PASSENGER", at(20))); // 예상 끝 260
        List<Send> out = decide(220, Map.of("S1", List.of(c("AGV-B01", 30)), "S2", List.of(c("AGV-B01", 30))));
        assertEquals(1, out.size(), "B01 하나뿐이면 한 셀에만");
        List<Send> two = decide(220, Map.of("S1", List.of(c("AGV-B01", 30), c("AGV-B02", 40)),
                "S2", List.of(c("AGV-B01", 30), c("AGV-B02", 40))));
        assertEquals(2, two.size());
        assertFalse(two.get(0).agvId().equals(two.get(1).agvId()), "두 셀에 서로 다른 AGV");
    }

    @Test
    void anAlreadyStagedAgvIsNotChosenForAnotherCell() {
        sentB01ToS2();
        assertTrue(p.onStart("S1", "V2", "PASSENGER", T0));
        assertEquals(List.of(), decide(230, Map.of("S1", List.of(c("AGV-B01", 30)))));
    }

    // ---- 6. 같은 START 가 두 번 와도 한 번만 ----
    @Test
    void theSameStartTwiceSendsOnlyOnceAndKeepsTheFirstStartTime() {
        startS2();
        assertFalse(p.onStart("S2", "V1", "CARGO", at(5)), "END 없이 같은 차의 START 는 무시");
        assertEquals(Optional.of(at(220)), p.expectedEnd("S2"), "시작 시각은 처음 것 그대로");
        Map<String, List<Candidate>> cands = Map.of("S2", List.of(c("AGV-B01", 30)));
        Send s = decide(180, cands).get(0);
        p.sent(s.cellId(), s.agvId(), "PARK-STAGE-1", s.travel(), at(180));
        assertFalse(p.onStart("S2", "V1", "CARGO", at(181)));
        assertEquals(List.of(), decide(181, Map.of("S2", List.of(c("AGV-B02", 30)))));
    }

    // ---- 7. 제한 시간이 지나면 선행 대기가 풀린다 ----
    @Test
    void stagingIsReleasedWhenLeg2IsStillNotReadyAfterTheTimeout() {
        sentB01ToS2();
        p.arrived("AGV-B01");
        assertEquals(List.of(), p.expire(at(280)), "예상 끝 220 + 60 = 280 까지는 기다린다");
        assertEquals(List.of(new Released("AGV-B01", "S2", PreStagePolicy.WORK_TIMEOUT)), p.expire(at(281)));
        assertFalse(p.isStaged("AGV-B01"));
        assertEquals(List.of(), decide(282, Map.of("S2", List.of(c("AGV-B02", 30)))), "그 작업에는 다시 보내지 않는다");
    }

    @Test
    void stagingIsReleasedWhenTheAgvDoesNotReachTheDockInTime() {
        sentB01ToS2(); // 180 에 보냄, 이동 30초 → 예상 도착 210, + 제한 60 = 270
        assertEquals(List.of(), p.expire(at(270)));
        assertEquals(List.of(new Released("AGV-B01", "S2", PreStagePolicy.ARRIVAL_TIMEOUT)), p.expire(at(271)));
        assertFalse(p.isStaged("AGV-B01"));
    }

    @Test
    void anArrivedAgvHasNoArrivalTimeout() {
        sentB01ToS2();
        p.arrived("AGV-B01");
        assertTrue(p.hasArrived("AGV-B01"));
        assertEquals(List.of(), p.expire(at(275)));
    }

    @Test
    void noStagingAfterTheTimeoutEvenIfNoAgvWasSent() {
        startS2();
        assertEquals(List.of(), decide(281, Map.of("S2", List.of(c("AGV-B01", 30)))),
                "예상 끝 + 제한 시간이 지난 작업에는 보내지 않는다");
    }

    // ---- leg 2 가 이미 ready 면 보내지 않는다 ----
    @Test
    void noSendWhenLeg2IsAlreadyReady() {
        startS2();
        List<Send> out = p.decide(at(200), vehicle -> vehicle.equals("V1"), DOCK_FREE,
                cell -> List.of(c("AGV-B01", 30)));
        assertEquals(List.of(), out);
    }

    // ---- END ----
    @Test
    void endOkKeepsTheStagedAgvForLeg2() {
        sentB01ToS2();
        p.arrived("AGV-B01");
        assertEquals(Optional.empty(), p.onEnd("S2", "V1", true));
        assertEquals(Optional.of("AGV-B01"), p.stagedAgvOf("S2"), "leg 2 가 그 AGV 에 붙을 때까지 둔다");
        assertEquals(List.of(), p.expire(at(1_000)), "END+OK 뒤에는 작업 제한 시간을 보지 않는다");
    }

    @Test
    void endNgReleasesAtOnceAndTheReworkStartIsANewWork() {
        sentB01ToS2();
        assertEquals(Optional.of(new Released("AGV-B01", "S2", PreStagePolicy.END_NG)), p.onEnd("S2", "V1", false));
        assertFalse(p.isStaged("AGV-B01"));
        assertTrue(p.onStart("S2", "V1", "CARGO", at(230)), "END 뒤의 START 는 재작업(새 작업)");
        Map<String, List<Candidate>> cands = Map.of("S2", List.of(c("AGV-B01", 30)));
        assertEquals(List.of(), decide(409, cands), "230 + 220 − 30 − 10 = 410");
        assertEquals(1, decide(410, cands).size());
    }

    @Test
    void releaseByAgvFreesTheCell() {
        sentB01ToS2();
        assertEquals(Optional.of(new Released("AGV-B01", "S2", "LINK_LOST")), p.release("AGV-B01", "LINK_LOST"));
        assertEquals(Optional.empty(), p.stagedAgvOf("S2"));
        assertEquals(Optional.empty(), p.release("AGV-B01", "LINK_LOST"), "두 번 풀어도 한 번만");
    }

    @Test
    void remembersTheOrderIdOfTheStagedAgv() {
        sentB01ToS2();
        assertEquals(Optional.of("PARK-STAGE-S2-AGV-B01-1"), p.orderOf("AGV-B01"));
        assertEquals(Optional.of("S2"), p.cellOf("AGV-B01"));
        assertEquals(List.of("AGV-B01"), p.stagedAgvs());
    }

    // ---- 8. 꺼짐이면 아무것도 하지 않는다 ----
    @Test
    void offDoesNothing() {
        p = policy(Settings.off());
        assertFalse(p.enabled());
        assertFalse(p.onStart("S2", "V1", "CARGO", T0));
        assertEquals(List.of(), decide(10_000, Map.of("S2", List.of(c("AGV-B01", 1)))));
        assertEquals(List.of(), p.expire(at(10_000)));
        assertFalse(p.isStaged("AGV-B01"));
    }

    @Test
    void defaultsAreOffWithMargin20AndTimeout60() {
        Settings off = Settings.off();
        assertFalse(off.enabled());
        assertEquals(Duration.ofSeconds(20), off.margin(), "도킹 접근·교차로 저속을 계산하지 않아 여유를 크게 잡는다");
        assertEquals(Duration.ofSeconds(60), off.timeout());
    }

    @Test
    void negativeSettingsAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> new Settings(true, Duration.ofSeconds(-1), Duration.ZERO));
        assertThrows(IllegalArgumentException.class, () -> new Settings(true, Duration.ZERO, Duration.ofSeconds(-1)));
        assertThrows(IllegalArgumentException.class, () -> new PreStagePolicy(ON, 0.0, Map.of(), Map.of(), Map.of()));
    }
}
