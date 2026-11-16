package com.sfaas3.team3.plan.dto;

import com.sfaas3.team3.plan.domain.StoredPlan;
import java.time.OffsetDateTime;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * 업로드 성공 응답 (POST /api/plans). 목록 항목 + duplicate.
 * 새 계획 201·duplicate=false, 같은 파일 재전송 200·duplicate=true (docs/design/plan-store.md 제안).
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record PlanUploadResponse(String planId, int version, String status, int rowCount, long total,
        OffsetDateTime createdAt, OffsetDateTime releasedAt, boolean duplicate) {

    public static PlanUploadResponse from(StoredPlan plan, boolean duplicate) {
        PlanResponse p = PlanResponse.from(plan);
        return new PlanUploadResponse(p.planId(), p.version(), p.status(), p.rowCount(), p.total(), p.createdAt(),
                p.releasedAt(), duplicate);
    }
}
