package com.sfaas3.team3.alert.dto;

import java.time.OffsetDateTime;
import java.util.List;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * 정지 위험 원인별 집계 (GET /api/line-stop-causes, docs/api/line-margins.md, T3-100).
 *
 * @param stopRisk    정지 위험에 닿은 경보(worst 여유 &lt; 0 또는 비움 불가)의 원인별 집계
 * @param warningOnly 주의만 있었던 경보(worst 여유 ≥ 0, worst 없음)의 원인별 집계
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record LineStopCauseSummaryResponse(OffsetDateTime from, OffsetDateTime to, List<CauseStat> stopRisk,
                                           List<CauseStat> warningOnly) {

    public LineStopCauseSummaryResponse {
        stopRisk = List.copyOf(stopRisk);
        warningOnly = List.copyOf(warningOnly);
    }

    /**
     * 원인 하나의 집계.
     *
     * @param primaryCause   calc.worst.primary_cause. worst가 없으면 UNKNOWN
     * @param count          경보 수
     * @param totalDurationS 경보가 열려 있던 시간의 합(초). 열려 있으면 지금까지. 기간 경계로 자르지 않는다
     * @param minMarginS     가장 낮은 worst 여유(초). null이면 비움 불가(minMarginState CANNOT_CLEAR) 또는 모름(UNKNOWN)
     * @param minMarginState NUMBER, CANNOT_CLEAR, UNKNOWN
     */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record CauseStat(String primaryCause, int count, long totalDurationS, Integer minMarginS,
                            String minMarginState) {
    }
}
