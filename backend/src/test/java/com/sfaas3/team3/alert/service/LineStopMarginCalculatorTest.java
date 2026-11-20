package com.sfaas3.team3.alert.service;

import static com.sfaas3.team3.alert.support.AlertFixtures.T0;
import static com.sfaas3.team3.alert.support.AlertFixtures.bf;
import static com.sfaas3.team3.alert.support.AlertFixtures.busyAgv;
import static com.sfaas3.team3.alert.support.AlertFixtures.carInBf;
import static com.sfaas3.team3.alert.support.AlertFixtures.carWorking;
import static com.sfaas3.team3.alert.support.AlertFixtures.equipment;
import static com.sfaas3.team3.alert.support.AlertFixtures.idleAgv;
import static com.sfaas3.team3.alert.support.AlertFixtures.line;
import static org.assertj.core.api.Assertions.assertThat;

import com.sfaas3.team3.alert.domain.Alert;
import com.sfaas3.team3.alert.domain.AlertLevel;
import com.sfaas3.team3.alert.domain.AlertMasterData;
import com.sfaas3.team3.alert.domain.AlertNote;
import com.sfaas3.team3.alert.domain.MarginCalc;
import com.sfaas3.team3.alert.support.AlertFixtures;
import com.sfaas3.team3.tracking.domain.EquipState;
import com.sfaas3.team3.tracking.domain.LineCondition;
import com.sfaas3.team3.tracking.repository.InMemoryCurrentStateStore;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * 정지 권고 여유 = T_full − T_clear (계약 §4). 택트 124초, BF 2칸.
 * 기본 장면: M5에 72초 전에 시작한 차 → t_next = 124 − 72 = 52초. 쉬는 AGV가 대기 장소(BF까지 18초)에 있다.
 */
class LineStopMarginCalculatorTest {

    private static final Instant NOW = T0.plusSeconds(600);

    private InMemoryCurrentStateStore store;
    private AlertBook book;
    private LineStopMarginCalculator calculator;

    @BeforeEach
    void setUp() {
        store = new InMemoryCurrentStateStore();
        book = new AlertBook();
        calculator = new LineStopMarginCalculator(store, AlertFixtures.master(), AlertFixtures.settings(),
                new AgvPositionEtaSource(store, AlertFixtures.master(), AlertFixtures.settings(), book));
    }

    /** 기본 장면: M5 차(t_next 52초) + 대기 장소의 쉬는 AGV(18초) */
    private void baseScene() {
        carWorking(store, "PV5-261116-0010", "CARGO", "M5", NOW, 72);
        idleAgv(store, "AGV-B01", "D_WB");
    }

    private MarginCalc calc() {
        return calculator.calculate(NOW).orElseThrow().calc();
    }

    // ---- BF 칸 수 ----

    @Test
    void BF_0칸이면_T_full은_두_칸_택트에_t_next를_더한다() {
        baseScene();
        bf(store, LineCondition.RUN, 0);

        MarginCalc calc = calc();

        assertThat(calc.tNext()).isEqualTo(52);
        assertThat(calc.tFull()).isEqualTo(2 * 124 + 52);
        assertThat(calc.etaAgv()).isEqualTo(18);
        assertThat(calc.etaCell()).isZero(); // BF가 비었다
        assertThat(calc.margin()).isEqualTo(300 - 18);
    }

    @Test
    void BF_1칸이고_목적_셀이_비었으면_AGV_시간만_뺀다() {
        baseScene();
        bf(store, LineCondition.RUN, 1);
        carInBf(store, "PV5-261116-0009", "CARGO", NOW, 30);

        MarginCalc calc = calc();

        assertThat(calc.tFull()).isEqualTo(124 + 52);
        assertThat(calc.etaCell()).isZero();
        assertThat(calc.margin()).isEqualTo(176 - 18);
    }

    @Test
    void BF_2칸이면_t_next만_남는다() {
        baseScene();
        bf(store, LineCondition.RUN, 2);
        carInBf(store, "PV5-261116-0008", "CARGO", NOW, 60);

        assertThat(calc().margin()).isEqualTo(52 - 18);
    }

    // ---- 빈 기준정보 (T3-24 빈 공장 시작) ----

    @Test
    void BF가_없는_빈_기준정보면_예외_없이_판단하지_않는다() {
        AlertMasterData empty = AlertMasterData.empty(Set.of());
        LineStopMarginCalculator noBf = new LineStopMarginCalculator(store, empty, AlertFixtures.settings(),
                new AgvPositionEtaSource(store, empty, AlertFixtures.settings(), book));
        bf(store, LineCondition.BLOCKED, 2); // 다른 기준정보의 BF 상태가 남아 있어도 보지 않는다

        assertThat(noBf.calculate(NOW)).isEmpty();
        assertThat(noBf.lineBlocked()).isFalse();
    }

    // ---- AGV ----

    @Test
    void 쉬는_AGV가_멀면_여유가_음수() {
        carWorking(store, "PV5-261116-0010", "CARGO", "M5", NOW, 72);
        idleAgv(store, "AGV-B02", "D_S1"); // BF까지 94초
        bf(store, LineCondition.RUN, 2);

        MarginCalc calc = calc();

        assertThat(calc.etaAgv()).isEqualTo(94);
        assertThat(calc.margin()).isEqualTo(52 - 94);
    }

    @Test
    void 가장_가까운_쉬는_AGV를_쓴다_작업_중인_AGV는_빼고() {
        baseScene();
        busyAgv(store, "AGV-B03", "D_BF"); // BF 바로 앞이지만 작업 중
        idleAgv(store, "AGV-B04", "D_CHB1"); // 16초
        bf(store, LineCondition.RUN, 0);

        assertThat(calc().etaAgv()).isEqualTo(16);
    }

    @Test
    void 쉬는_차체_AGV가_없으면_무한대이고_원인은_AGV_부족() {
        carWorking(store, "PV5-261116-0010", "CARGO", "M5", NOW, 72);
        busyAgv(store, "AGV-B01", "D_WB");
        AlertFixtures.agv(store, "AGV-B02", "D_WB", "", List.of(), 80, true); // 통신 끊김
        AlertFixtures.agv(store, "AGV-B03", "D_WB", "", List.of(), 15, false); // 충전 필요
        // AGV-B04는 받은 적 없음
        bf(store, LineCondition.RUN, 1);

        MarginResult result = calculator.calculate(NOW).orElseThrow();

        assertThat(result.calc().etaAgv()).isInfinite();
        assertThat(result.calc().margin()).isEqualTo(Double.NEGATIVE_INFINITY);
        assertThat(result.causes()).extracting(AlertNote::code).containsExactly(AlertNote.BODY_AGV_SHORTAGE);
        assertThat(result.causes().getFirst().message())
                .contains("쉬는 차체 AGV 없음", "작업 중 1대", "충전 필요 1대", "통신 끊김 1대", "받은 적 없음 1대");
        // 배정할 쉬는 AGV가 없으니 "우선 배정"을 권하지 않고 못 하는 이유를 보인다 (T3-87 5번)
        assertThat(result.actions()).containsExactly(
                new AlertNote(AlertNote.ACTION_UNAVAILABLE, "AGV 우선 배정 불가: 쉬는 차체 AGV 없음"));
    }

    @Test
    void 진행_없음_AGV가_있으면_AGV_부족_설명에_적고_조치는_AGV_배정_대신_사람_할_일() {
        carWorking(store, "PV5-261116-0010", "CARGO", "M5", NOW, 72);
        idleAgv(store, "AGV-B04", "D_Q1"); // 모양은 쉬는 AGV지만 진행 없음 (11/18 B04)
        AlertNote callFms = new AlertNote(AlertNote.CALL_FMS, "FMS 담당 호출: AGV-B04 작업 상태 불일치");
        book.put(Alert.open(AgvStallJudge.key("AGV-B04"), AlertLevel.WARNING,
                List.of(new AlertNote("AGV_STALLED", "AGV-B04 진행 없음")), List.of(callFms), T0,
                T0.plusSeconds(20)).withId(1)); // T0(18:00:00 KST)부터 멈춤
        bf(store, LineCondition.RUN, 1);

        MarginResult result = calculator.calculate(NOW).orElseThrow();

        assertThat(result.calc().etaAgv()).isInfinite(); // 쉬는 AGV로 세지 않는다
        assertThat(result.causes().getFirst().message()).contains("진행 없음 1대", "진행 없음: AGV-B04(D_Q1, 18:00:00부터)");
        assertThat(result.actions()).containsExactly(callFms);
    }

    // ---- 목적 셀 ----

    @Test
    void 목적_셀이_바쁘면_남은_작업_시간이_T_clear가_된다() {
        baseScene();
        bf(store, LineCondition.RUN, 1);
        carInBf(store, "PV5-261116-0009", "CARGO", NOW, 30);
        carWorking(store, "PV5-261116-0007", "CARGO", "S2", NOW, 100); // S2 사이클 220 → 남은 120
        equipment(store, "S4-EQ2", EquipState.FAULT); // 넘침 셀 S4는 고장

        MarginResult result = calculator.calculate(NOW).orElseThrow();

        assertThat(result.calc().etaCell()).isEqualTo(120);
        assertThat(result.calc().tClear()).isEqualTo(120);
        assertThat(result.calc().margin()).isEqualTo(176 - 120);
        assertThat(result.causes()).extracting(AlertNote::code)
                .containsExactly(AlertNote.CELL_FULL, AlertNote.BODY_AGV_SHORTAGE); // 여유를 더 깎은 것부터
        assertThat(result.causes().getFirst().message()).contains("S2", "120초", "S4(S4-EQ2 FAULT)");
        assertThat(result.actions()).extracting(AlertNote::code)
                .doesNotContain(AlertNote.USE_S4); // S4도 고장이라 제안하지 않는다
        assertThat(result.actions()).contains(
                new AlertNote(AlertNote.ACTION_UNAVAILABLE, "S4 대체 투입 불가: S4 고장(S4-EQ2 FAULT)"));
    }

    @Test
    void 기본_셀이_바쁘고_넘침_셀이_비었으면_넘침_셀로_0초() {
        baseScene();
        bf(store, LineCondition.RUN, 1);
        carInBf(store, "PV5-261116-0009", "CARGO", NOW, 30);
        carWorking(store, "PV5-261116-0007", "CARGO", "S2", NOW, 100);

        MarginResult result = calculator.calculate(NOW).orElseThrow();

        assertThat(result.calc().etaCell()).isZero();
        // S4가 비어 있고 고장도 아니니 실제로 할 수 있는 대응이다 (T3-87 5번)
        assertThat(result.actions()).contains(new AlertNote(AlertNote.USE_S4, "S4(유연 셀) 대체 투입"));
    }

    @Test
    void 넘침_셀_S4의_사이클은_그_차_사양의_기본_셀_값() {
        baseScene();
        bf(store, LineCondition.RUN, 1);
        carInBf(store, "PV5-261116-0009", "CARGO", NOW, 30);
        equipment(store, "S2-EQ1", EquipState.FAULT); // 기본 셀 S2 고장
        carWorking(store, "PV5-261116-0006", "CARGO", "S4", NOW, 200); // S4 = S2 사이클 220 → 남은 20

        MarginResult result = calculator.calculate(NOW).orElseThrow();

        assertThat(result.calc().etaCell()).isEqualTo(20);
        // S4에 차가 있으면 대체 투입을 권하지 않고 이유를 보인다 (T3-87 5번, 예전에는 USE_S4를 냈다)
        assertThat(result.actions()).extracting(AlertNote::code).doesNotContain(AlertNote.USE_S4);
        assertThat(result.actions()).contains(
                new AlertNote(AlertNote.ACTION_UNAVAILABLE, "S4 대체 투입 불가: S4 작업 중, 남은 20초"));
    }

    // ---- BF 꽉 참과 입고 차단 (T3-87 3번) ----

    @Test
    void BF_1칸_찼으면_꽉_참은_다음_차_52초_입고_차단은_176초이고_여유는_입고_차단으로_계산한다() {
        baseScene(); // t_next 52, 쉬는 AGV 18초
        bf(store, LineCondition.RUN, 1);

        MarginCalc c = calc();

        assertThat(c.tBfFull()).isEqualTo(52);
        assertThat(c.tFull()).isEqualTo(176);
        assertThat(c.margin()).isEqualTo(176 - 18); // 3번 전과 같다
    }

    // ---- 실행할 수 있는 대응만 (T3-87 5번) ----

    @Test
    void 쉬는_AGV가_있으면_우선_배정을_권한다() {
        baseScene();
        bf(store, LineCondition.RUN, 1);

        MarginResult result = calculator.calculate(NOW).orElseThrow();

        assertThat(result.actions()).containsExactly(
                new AlertNote(AlertNote.PRIORITIZE_IDLE_AGV, "유휴 차체 AGV를 BF에 우선 배정"));
    }

    @Test
    void BF_픽업_담당_AGV가_오고_있으면_AGV_배정을_권하지_않는다() {
        LineStopMarginCalculator withPickup = new LineStopMarginCalculator(store, AlertFixtures.master(),
                AlertFixtures.settings(), new BfPickupEtaSource(store, AlertFixtures.master(), book,
                new AgvPositionEtaSource(store, AlertFixtures.master(), AlertFixtures.settings(), book),
                BfPickupEtaSource.DEFAULT_STALE_AFTER));
        carWorking(store, "PV5-261116-0010", "CARGO", "M5", NOW, 72);
        busyAgv(store, "AGV-B01", "D_S2");
        store.putTask(new com.sfaas3.team3.tracking.domain.FmsTask("T-1", "BODY_TRANSFER", "TO_PICKUP",
                "PV5-261116-0009", "PLAN-261116-01", 9, "CARGO", 1, "ST-BF-OUT", "ST-S2-N", null, null, "AGV-B01",
                90, null, 2, NOW, NOW, 40));
        bf(store, LineCondition.RUN, 1);

        MarginResult result = withPickup.calculate(NOW).orElseThrow();

        assertThat(result.calc().etaAgv()).isEqualTo(40);
        assertThat(result.actions()).extracting(AlertNote::code)
                .doesNotContain(AlertNote.PRIORITIZE_IDLE_AGV, AlertNote.ACTION_UNAVAILABLE);
    }

    @Test
    void 기본_셀이_비어_있으면_S4를_권하지_않는다() {
        baseScene();
        bf(store, LineCondition.RUN, 1);
        carInBf(store, "PV5-261116-0009", "CARGO", NOW, 30); // S2·S4 모두 비었다

        MarginResult result = calculator.calculate(NOW).orElseThrow();

        assertThat(result.actions()).extracting(AlertNote::code)
                .doesNotContain(AlertNote.USE_S4, AlertNote.ACTION_UNAVAILABLE);
    }

    @Test
    void 기본_셀과_S4가_모두_작업_중이면_S4를_권하지_않고_남은_시간을_적는다() {
        baseScene();
        bf(store, LineCondition.RUN, 1);
        carInBf(store, "PV5-261116-0009", "CARGO", NOW, 30);
        carWorking(store, "PV5-261116-0007", "CARGO", "S2", NOW, 100); // 남은 120
        carWorking(store, "PV5-261116-0006", "CARGO", "S4", NOW, 180); // 남은 40

        MarginResult result = calculator.calculate(NOW).orElseThrow();

        assertThat(result.calc().etaCell()).isEqualTo(40);
        assertThat(result.actions()).containsExactly(
                new AlertNote(AlertNote.PRIORITIZE_IDLE_AGV, "유휴 차체 AGV를 BF에 우선 배정"),
                new AlertNote(AlertNote.ACTION_UNAVAILABLE, "S4 대체 투입 불가: S4 작업 중, 남은 40초"));
    }

    @Test
    void 사이클이_끝났어도_S4에_차가_남아_있으면_작업_중이다() {
        baseScene();
        bf(store, LineCondition.RUN, 1);
        carInBf(store, "PV5-261116-0009", "CARGO", NOW, 30);
        carWorking(store, "PV5-261116-0007", "CARGO", "S2", NOW, 100);
        carWorking(store, "PV5-261116-0006", "CARGO", "S4", NOW, 300); // 사이클 220 넘음, 아직 나가지 않음

        MarginResult result = calculator.calculate(NOW).orElseThrow();

        assertThat(result.actions()).extracting(AlertNote::code).doesNotContain(AlertNote.USE_S4);
        assertThat(result.actions()).contains(
                new AlertNote(AlertNote.ACTION_UNAVAILABLE, "S4 대체 투입 불가: S4 작업 중, 남은 0초"));
    }

    @Test
    void 목적_셀이_모두_고장이면_무한대이고_원인은_셀_고장() {
        baseScene();
        bf(store, LineCondition.RUN, 1);
        carInBf(store, "PV5-261116-0009", "CARGO", NOW, 30);
        equipment(store, "S2-EQ2", EquipState.FAULT);
        equipment(store, "S4-EQ1", EquipState.COMM_LOST);

        MarginResult result = calculator.calculate(NOW).orElseThrow();

        assertThat(result.calc().etaCell()).isInfinite();
        assertThat(result.calc().margin()).isEqualTo(Double.NEGATIVE_INFINITY);
        assertThat(result.causes().getFirst().code()).isEqualTo(AlertNote.CELL_FAULT);
        assertThat(result.causes().getFirst().message()).contains("S2(S2-EQ2 FAULT)", "S4(S4-EQ1 COMM_LOST)");
    }

    @Test
    void BF_맨_앞_차가_CHASSIS면_셀이_없으니_0초() {
        baseScene();
        bf(store, LineCondition.RUN, 1);
        carInBf(store, "PV5-261116-0005", "CHASSIS", NOW, 30);
        equipment(store, "S2-EQ2", EquipState.FAULT);
        equipment(store, "S4-EQ1", EquipState.FAULT);

        assertThat(calc().etaCell()).isZero();
    }

    @Test
    void BF_맨_앞은_가장_먼저_도착한_차() {
        baseScene();
        bf(store, LineCondition.RUN, 2);
        carInBf(store, "PV5-261116-0003", "CHASSIS", NOW, 10); // 나중에 옴
        carInBf(store, "PV5-261116-0002", "CARGO", NOW, 90); // 먼저 옴 → 맨 앞
        equipment(store, "S2-EQ2", EquipState.FAULT);
        equipment(store, "S4-EQ1", EquipState.FAULT);

        assertThat(calc().etaCell()).isInfinite(); // CARGO 기준
    }

    // ---- t_next ----

    @Test
    void M5에_차가_없으면_앞_구역의_차를_기준으로_남은_구역마다_택트를_더한다() {
        idleAgv(store, "AGV-B01", "D_WB");
        carWorking(store, "PV5-261116-0011", "CARGO", "M3", NOW, 24); // M3 남은 100 + M4·M5 248
        bf(store, LineCondition.RUN, 2);

        assertThat(calc().tNext()).isEqualTo(100 + 2 * 124);
    }

    @Test
    void 라인에_차가_없으면_여유는_무한대() {
        idleAgv(store, "AGV-B01", "D_WB"); // 라인에 차가 없다
        bf(store, LineCondition.RUN, 2);

        assertThat(calc().margin()).isEqualTo(Double.POSITIVE_INFINITY);
    }

    // ---- 계산하지 않는 경우 ----

    @Test
    void BF_상태를_모르거나_통신_끊김이면_계산하지_않는다() {
        baseScene();
        assertThat(calculator.calculate(NOW)).isEmpty();

        bf(store, LineCondition.COMM_LOST, 1);
        assertThat(calculator.calculate(NOW)).isEmpty();
    }

    @Test
    void M5나_BF가_BLOCKED면_라인이_막힌_것() {
        baseScene();
        bf(store, LineCondition.RUN, 2);
        assertThat(calculator.lineBlocked()).isFalse();

        line(store, "M5", LineCondition.BLOCKED);
        assertThat(calculator.lineBlocked()).isTrue();
    }
}
