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
}
