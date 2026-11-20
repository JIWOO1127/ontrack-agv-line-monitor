package com.sfaas3.team3.alert.domain;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** 여유와 여유 상태: margin_s가 null인 두 경우(비울 수 없음 / 만차 위험 없음)를 나눈다 (decision D-062) */
class MarginCalcTest {

    private static final double INF = Double.POSITIVE_INFINITY;

    private static MarginCalc calc(double tFull, double tClear) {
        return new MarginCalc(2, 2, 124, tFull, tFull, tClear, tClear, 0);
    }

    @Test
    void 둘_다_숫자면_여유는_뺀_값이고_상태는_NUMBER() {
        MarginCalc c = calc(52, 88);

        assertThat(c.margin()).isEqualTo(-36);
        assertThat(c.state()).isEqualTo(MarginState.NUMBER);
    }

    @Test
    void T_clear만_무한대면_비울_수_없어_위험하다_CANNOT_CLEAR() {
        MarginCalc c = calc(52, INF); // 쉬는 차체 AGV 없음, 목적 셀 고장 등

        assertThat(c.margin()).isEqualTo(Double.NEGATIVE_INFINITY);
        assertThat(c.state()).isEqualTo(MarginState.CANNOT_CLEAR);
    }

    @Test
    void T_full이_무한대면_만차가_되지_않아_안전하다_NO_RISK() {
        MarginCalc c = calc(INF, 88); // 메인 라인에 차가 없다

        assertThat(c.margin()).isEqualTo(INF);
        assertThat(c.state()).isEqualTo(MarginState.NO_RISK);
    }

    @Test
    void 둘_다_무한대면_만차가_되지_않는_쪽이_먼저다_NO_RISK() {
        MarginCalc c = calc(INF, INF); // 차도 없고 AGV도 없다: BF가 찰 일이 없으니 비울 필요도 없다

        assertThat(c.margin()).isEqualTo(INF);
        assertThat(c.state()).isEqualTo(MarginState.NO_RISK);
    }

    // ---- BF가 실제로 꽉 차는 시점 t_bf_full과 입고 차단 시점 t_full (T3-87 3번) ----
    // 택트 124초, BF 2칸, 다음 차가 M5를 나오기까지 52초

    private static MarginCalc bf(int occupied, double tNext) {
        int free = Math.max(0, 2 - occupied);
        return new MarginCalc(occupied, 2, 124, tNext, free * 124 + tNext, 40, 40, 0);
    }

    @Test
    void BF_1칸_찼으면_다음_차가_들어올_때_꽉_차고_그다음_차가_막힌다() {
        MarginCalc c = bf(1, 52); // 슬랙 11/20 예시

        assertThat(c.tBfFull()).isEqualTo(52);
        assertThat(c.tFull()).isEqualTo(176); // 입고 차단: 여유는 이것으로 계산한다
        assertThat(c.margin()).isEqualTo(176 - 40); // 여유는 바뀌지 않는다
    }

    @Test
    void BF가_비었으면_두_대째가_들어올_때_꽉_찬다() {
        MarginCalc c = bf(0, 52);

        assertThat(c.tBfFull()).isEqualTo(124 + 52);
        assertThat(c.tFull()).isEqualTo(2 * 124 + 52);
    }

    @Test
    void 이미_꽉_찼으면_0초() {
        assertThat(bf(2, 52).tBfFull()).isZero();
        assertThat(new MarginCalc(3, 2, 124, 52, 52, 40, 40, 0).tBfFull()).isZero(); // 점유가 칸 수보다 많아도
    }

    @Test
    void 메인_라인에_차가_없으면_빈_칸이_있을_때_무한대이고_이미_꽉_찼으면_0초() {
        assertThat(bf(1, INF).tBfFull()).isInfinite();
        assertThat(bf(2, INF).tBfFull()).isZero();
    }

    // ---- 판단 불가 UNKNOWN (T3-87 4번): 모름이 판정을 바꿀 수 있을 때만 ----

    /** t_full 176초. AGV 쪽 시간 etaAgv, 셀 쪽 시간 etaCell, AGV 쪽 무한대에 모르는 AGV가 섞였는지 agvUnknown */
    private static MarginCalc clear(double etaAgv, double etaCell, boolean agvUnknown) {
        return new MarginCalc(1, 2, 124, 52, 176, Math.max(etaAgv, etaCell), etaAgv, etaCell, agvUnknown);
    }

    @Test
    void AGV_쪽이_무한대이고_모르는_AGV가_있으면_UNKNOWN() {
        MarginCalc c = clear(INF, 0, true); // 통신 끊김·받은 적 없음 등이 있어 오는 AGV가 있을 수도 있다

        assertThat(c.state()).isEqualTo(MarginState.UNKNOWN);
        assertThat(c.margin()).isEqualTo(Double.NEGATIVE_INFINITY); // 여유 숫자는 없다
    }

    @Test
    void AGV_쪽이_무한대여도_모두_확정이면_CANNOT_CLEAR() {
        assertThat(clear(INF, 0, false).state()).isEqualTo(MarginState.CANNOT_CLEAR); // 모두 작업 중·충전 필요 등
    }

    @Test
    void 셀이_모두_고장이면_AGV_쪽을_몰라도_CANNOT_CLEAR() {
        assertThat(clear(INF, INF, true).state()).isEqualTo(MarginState.CANNOT_CLEAR); // 와도 내려놓을 곳이 없다
        assertThat(clear(18, INF, true).state()).isEqualTo(MarginState.CANNOT_CLEAR);
    }

    @Test
    void 숫자가_나오면_모름이_섞여도_NUMBER() {
        assertThat(clear(18, 0, true).state()).isEqualTo(MarginState.NUMBER);
    }

    @Test
    void 메인_라인에_차가_없으면_모름이_있어도_NO_RISK() {
        assertThat(new MarginCalc(1, 2, 124, INF, INF, INF, INF, 0, true).state()).isEqualTo(MarginState.NO_RISK);
    }

    @Test
    void 예전_생성자는_모름_없음() {
        assertThat(new MarginCalc(1, 2, 124, 52, 176, INF, INF, 0).agvUnknown()).isFalse();
        assertThat(new MarginCalc(1, 2, 124, 52, 176, INF, INF, 0, true).cellUnknown()).isFalse();
    }

    // ---- 셀 쪽 모름 (T3-93: 결품 셀의 키트 공급 ETA가 무효) ----

    /** 셀 쪽 무한대에 모르는 셀(공급 ETA 무효인 결품 셀)이 섞였는지 cellUnknown */
    private static MarginCalc clear(double etaAgv, double etaCell, boolean agvUnknown, boolean cellUnknown) {
        return new MarginCalc(1, 2, 124, 52, 176, Math.max(etaAgv, etaCell), etaAgv, etaCell, agvUnknown,
                cellUnknown);
    }

    @Test
    void 셀_쪽이_무한대이고_모르는_셀이_있으면_UNKNOWN() {
        assertThat(clear(18, INF, false, true).state()).isEqualTo(MarginState.UNKNOWN); // 키트가 곧 올 수도 있다
        assertThat(clear(INF, INF, true, true).state()).isEqualTo(MarginState.UNKNOWN); // 양쪽 다 모름
    }

    @Test
    void 셀_쪽을_몰라도_AGV_쪽이_확정_무한대면_CANNOT_CLEAR() {
        // 올 AGV가 확정적으로 없으면 셀이 비어도 BF를 못 비운다
        assertThat(clear(INF, INF, false, true).state()).isEqualTo(MarginState.CANNOT_CLEAR);
    }

    @Test
    void 셀_쪽이_모두_확정_무한대면_CANNOT_CLEAR() {
        assertThat(clear(18, INF, false, false).state()).isEqualTo(MarginState.CANNOT_CLEAR); // 고장·공급 없는 결품
    }

    @Test
    void 셀_쪽_숫자가_나오면_모르는_셀이_있어도_NUMBER() {
        assertThat(clear(18, 260, false, true).state()).isEqualTo(MarginState.NUMBER); // 다른 셀이 받을 수 있다
    }
}
