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
}
