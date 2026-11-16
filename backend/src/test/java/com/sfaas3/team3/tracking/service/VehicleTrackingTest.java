package com.sfaas3.team3.tracking.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import com.sfaas3.team3.tracking.domain.ProductionSummary;
import com.sfaas3.team3.tracking.domain.StepRecord;
import com.sfaas3.team3.tracking.domain.Vehicle;
import com.sfaas3.team3.tracking.support.Messages.Msg;
import com.sfaas3.team3.tracking.support.Messages;
import com.sfaas3.team3.tracking.support.MutableClock;
import com.sfaas3.team3.tracking.support.TestMasterData;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class VehicleTrackingTest {

    private static final String BODY = "PV5-261116-0001";

    private final MutableClock clock = new MutableClock(Instant.parse("2026-11-16T01:00:00Z"));
    private final TrackingService service = new TrackingService(TestMasterData.basic(), clock);
    private final Messages msg = new Messages(clock);

    @Test
    void U1_등록부터_OUT까지_마치면_완료되고_재공에서_빠진다() {
        accept(msg.register(BODY, "CARGO"));
        for (String stepId : List.of("M1", "M2", "M3", "M4", "M5")) {
            arriveStartEnd(stepId, null);
        }
        accept(msg.step(BODY, "BF", "ARRIVE"));
        accept(msg.step(BODY, "BF", "END"));
        for (String stepId : List.of("S2", "Q1", "Q2", "Q3")) {
            arriveStartEnd(stepId, "OK");
        }
        accept(msg.step(BODY, "OUT", "ARRIVE"));

        assertThat(service.production()).isEqualTo(new ProductionSummary(0, 1)); // OUT 전: 재공 1

        accept(msg.step(BODY, "OUT", "END"));

        assertThat(service.production()).isEqualTo(new ProductionSummary(1, 0));
        Vehicle vehicle = service.vehicle(BODY).orElseThrow();
        assertThat(vehicle.completed()).isTrue();
        assertThat(vehicle.steps()).hasSize(11);
        assertThat(vehicle.outOfOrder()).isFalse();
    }

    @Test
    void U3_END가_START보다_먼저_와도_거부하지_않고_순서_이상으로_기록한다() {
        accept(msg.register(BODY, "CARGO"));
        accept(msg.step(BODY, "Q2", "ARRIVE"));
        Instant startTs = clock.instant();                      // START는 이 시각에 일어났지만
        clock.advance(Duration.ofSeconds(3));
        Instant endTs = clock.instant();
        accept(msg.stepWithResult(BODY, "Q2", "END", "OK", null)); // END가 먼저 도착하고
        accept(msg.step(BODY, "Q2", "START").with("ts", Messages.kst(startTs))); // START가 늦게 도착

        Vehicle vehicle = service.vehicle(BODY).orElseThrow();
        assertThat(vehicle.steps()).hasSize(1); // 늦은 START는 새 회차가 아니다
        StepRecord q2 = vehicle.steps().get(0);
        assertThat(q2.round()).isEqualTo(1);
        assertThat(q2.startedAt()).isEqualTo(startTs); // 기록은 ts 기준 (D-008)
        assertThat(q2.endedAt()).isEqualTo(endTs);
        assertThat(q2.outOfOrder()).isTrue();
        assertThat(vehicle.outOfOrder()).isTrue();
    }

    @Test
    void U3_등록보다_STEP이_먼저_오면_차량을_만들고_순서_이상으로_기록한다() {
        accept(msg.step(BODY, "M1", "ARRIVE"));

        assertThat(service.vehicle(BODY).orElseThrow().outOfOrder()).isTrue();

        accept(msg.register(BODY, "CARGO"));

        Vehicle vehicle = service.vehicle(BODY).orElseThrow();
        assertThat(vehicle.spec()).isEqualTo("CARGO");
        assertThat(vehicle.steps()).hasSize(1);
        assertThat(vehicle.outOfOrder()).isTrue(); // 늦게 등록돼도 표시는 남긴다
        assertThat(service.production().wip()).isEqualTo(1);
    }

    @Test
    void U3_START가_없는_공정_BF는_ARRIVE_END만_와도_순서_이상이_아니다() {
        accept(msg.register(BODY, "CARGO"));
        accept(msg.step(BODY, "BF", "ARRIVE"));
        accept(msg.step(BODY, "BF", "END"));

        assertThat(service.vehicle(BODY).orElseThrow().outOfOrder()).isFalse();
    }

    @Test
    void U4_NG_판정_뒤_같은_공정을_다시_하면_재작업_2회차로_기록한다() {
        accept(msg.register(BODY, "CARGO"));
        accept(msg.step(BODY, "S4", "ARRIVE"));
        accept(msg.step(BODY, "S4", "START"));
        accept(msg.stepWithResult(BODY, "S4", "END", "NG", "NG01"));

        assertThat(service.vehicle(BODY).orElseThrow().reworked()).isFalse(); // 아직 재작업 전

        accept(msg.step(BODY, "S4", "START")); // 재작업은 ARRIVE 없이 START부터 (D-020)
        accept(msg.stepWithResult(BODY, "S4", "END", "OK", null));

        Vehicle vehicle = service.vehicle(BODY).orElseThrow();
        assertThat(vehicle.reworked()).isTrue();
        assertThat(vehicle.outOfOrder()).isFalse();
        assertThat(vehicle.steps())
                .extracting(StepRecord::stepId, StepRecord::round, StepRecord::result, StepRecord::ngCode)
                .containsExactly(
                        tuple("S4", 1, "NG", "NG01"),
                        tuple("S4", 2, "OK", null));
    }

    @Test
    void A2_ARRIVE가_START보다_늦게_오면_같은_회차의_ARRIVE_칸을_채운다() {
        accept(msg.register(BODY, "CARGO"));
        Instant arriveTs = clock.instant();                       // ARRIVE는 이 시각에 일어났지만
        clock.advance(Duration.ofSeconds(1));
        accept(msg.step(BODY, "M1", "START"));                     // START가 먼저 도착하고
        accept(msg.step(BODY, "M1", "ARRIVE").with("ts", Messages.kst(arriveTs))); // ARRIVE가 늦게 도착

        Vehicle vehicle = service.vehicle(BODY).orElseThrow();
        assertThat(vehicle.steps()).hasSize(1);                    // 회차 1개
        StepRecord m1 = vehicle.steps().get(0);
        assertThat(m1.round()).isEqualTo(1);
        assertThat(m1.arrivedAt()).isEqualTo(arriveTs);
        assertThat(m1.startedAt()).isNotNull();
        assertThat(m1.outOfOrder()).isTrue();                      // 도착 순서가 틀렸다는 표시는 남긴다 (D-008)
    }

    @Test
    void A2_END_뒤에_다시_START가_오면_재작업_2회차다() {
        accept(msg.register(BODY, "CARGO"));
        accept(msg.step(BODY, "S2", "ARRIVE"));
        accept(msg.step(BODY, "S2", "START"));
        accept(msg.step(BODY, "S2", "START")); // END 전 START가 또 오면 새 회차가 아니다
        accept(msg.stepWithResult(BODY, "S2", "END", "NG", "NG02"));
        accept(msg.step(BODY, "S2", "START")); // END 뒤 START = 재작업

        assertThat(service.vehicle(BODY).orElseThrow().steps())
                .extracting(StepRecord::stepId, StepRecord::round)
                .containsExactly(tuple("S2", 1), tuple("S2", 2));
    }

    @Test
    void A2_END_뒤에_다시_ARRIVE가_와도_2회차다() {
        accept(msg.register(BODY, "CARGO"));
        accept(msg.step(BODY, "Q1", "ARRIVE"));
        accept(msg.step(BODY, "Q1", "START"));
        accept(msg.stepWithResult(BODY, "Q1", "END", "NG", "NG05"));
        accept(msg.step(BODY, "Q1", "ARRIVE"));

        assertThat(service.vehicle(BODY).orElseThrow().steps())
                .extracting(StepRecord::round)
                .containsExactly(1, 2);
    }

    private void arriveStartEnd(String stepId, String result) {
        accept(msg.step(BODY, stepId, "ARRIVE"));
        accept(msg.step(BODY, stepId, "START"));
        accept(msg.stepWithResult(BODY, stepId, "END", result, null));
    }

    /** 1초 간격으로 보낸다. 실제 메시지처럼 ts가 조금씩 늘어난다. */
    private void accept(Msg m) {
        HandleResult result = service.handle(m.topic(), m.json());
        assertThat(result.status()).isEqualTo(HandleResult.Status.ACCEPTED);
        clock.advance(Duration.ofSeconds(1));
    }
}
