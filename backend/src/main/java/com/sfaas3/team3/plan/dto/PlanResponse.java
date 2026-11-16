package com.sfaas3.team3.plan.dto;

import com.sfaas3.team3.plan.domain.StoredPlan;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * 계획 목록 항목 (GET /api/plans items[], 발행 응답). JSON snake_case, 시각은 +09:00 밀리초.
 *
 * @param rowCount 데이터 행 수
 * @param total    이 계획의 qty 합계(계획 대수). 목록 바깥의 total(계획 건수)과 다르다
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record PlanResponse(String planId, int version, String status, int rowCount, long total,
        OffsetDateTime createdAt, OffsetDateTime releasedAt) {

    private static final ZoneOffset KST = ZoneOffset.ofHours(9);

    public static PlanResponse from(StoredPlan plan) {
        return new PlanResponse(plan.planId(), plan.version(), plan.status().name(), plan.rowCount(),
                plan.totalQty(), kst(plan.createdAt()), kst(plan.releasedAt()));
    }

    static OffsetDateTime kst(Instant instant) {
        return instant == null ? null : instant.truncatedTo(ChronoUnit.MILLIS).atOffset(KST);
    }
}
