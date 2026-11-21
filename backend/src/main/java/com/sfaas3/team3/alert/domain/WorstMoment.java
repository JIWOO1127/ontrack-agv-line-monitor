package com.sfaas3.team3.alert.domain;

import java.time.Instant;
import java.util.List;

/**
 * 정지 위험 경보 1건의 가장 위험했던 순간 (T3-100). calc jsonb의 worst = {margin_s, primary_cause, causes, at}.
 * 원인별 집계(GET /api/line-stop-causes)가 이 값으로 경보를 묶는다.
 *
 * @param marginS      그때 여유(초, 경보 margin_s와 같이 내림). null = 비움 불가(−∞). +∞·판단 불가는 들어오지 않는다
 * @param primaryCause 그때 결정 원인. T_clear가 0이었으면 null
 * @param causes       그때 원인 줄
 * @param at           그 순간(판정 시각)
 */
public record WorstMoment(Integer marginS, LineStopCause primaryCause, List<AlertNote> causes, Instant at) {

    public WorstMoment {
        causes = List.copyOf(causes);
    }

    /**
     * 이번 계산으로 가장 위험했던 순간을 다시 정한다. 여유가 더 낮아질 때만 바꾸고, 아니면 current를 그대로 돌려준다.
     * - 비움 불가(CANNOT_CLEAR, −∞)가 가장 낮다. 이미 비움 불가였으면 처음 닿은 순간을 남긴다
     * - 숫자(NUMBER)는 내림한 초가 지금 worst보다 작을 때만. 같으면 먼저 닿은 순간을 남긴다
     * - 판단 불가(UNKNOWN)는 숫자가 없으니 바꾸지 않는다. 만차 위험 없음(NO_RISK, +∞)은 낮아진 것이 아니다
     *
     * @param current 지금까지의 worst. 없으면 null
     */
    public static WorstMoment next(WorstMoment current, MarginCalc calc, List<AlertNote> causes, Instant now) {
        return switch (calc.state()) {
            case UNKNOWN, NO_RISK -> current;
            case CANNOT_CLEAR -> current == null || current.marginS() != null
                    ? new WorstMoment(null, calc.primaryCause(), causes, now) : current;
            case NUMBER -> {
                int margin = (int) Math.floor(calc.margin()); // 경보 margin_s와 같은 내림
                boolean lower = current == null || (current.marginS() != null && margin < current.marginS());
                yield lower ? new WorstMoment(margin, calc.primaryCause(), causes, now) : current;
            }
        };
    }
}
