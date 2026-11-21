package com.sfaas3.team3.alert.domain;

import java.time.Instant;

/**
 * 여유시간 이력 1행 (line_margin_sample, V10, T3-100). 초 값은 정수, 무한대는 null.
 *
 * @param at           5초 칸의 시작 시각(실제 계산 시각과 최대 1초 차이)
 * @param marginS      여유(초, 내림). marginState가 NUMBER가 아니면 null
 * @param level        그 순간 열린 LINE_STOP_RISK 단계. 열린 경보가 없으면 null
 * @param primaryCause 결정 원인. T_clear가 0이면 null
 */
public record LineMarginSample(Instant at, Integer marginS, MarginState marginState, AlertLevel level,
                               LineStopCause primaryCause, Integer tFullS, Integer tClearS, Integer etaAgvS,
                               Integer etaCellS, int bfOccupied) {

    /** 계산 값 → 1행. 여유는 경보 margin_s와 같이 내림, 나머지 초는 응답(calc)과 같이 반올림 */
    public static LineMarginSample of(Instant at, MarginCalc calc, AlertLevel level) {
        MarginState state = calc.state();
        Integer margin = state == MarginState.NUMBER ? (int) Math.floor(calc.margin()) : null;
        return new LineMarginSample(at, margin, state, level, calc.primaryCause(), seconds(calc.tFull()),
                seconds(calc.tClear()), seconds(calc.etaAgv()), seconds(calc.etaCell()), calc.bfOccupied());
    }

    private static Integer seconds(double value) {
        return Double.isInfinite(value) ? null : (int) Math.round(value);
    }
}
