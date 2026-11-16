package com.sfaas3.team3.tracking.dto;

import com.sfaas3.team3.tracking.domain.Vehicle;
import java.time.OffsetDateTime;
import java.util.List;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * 차량 1대. 목록 항목 = 상세 = /topic/vehicles 메시지 (docs/api/tracking.md).
 *
 * @param status      IN_PROGRESS, DONE (공통 코드 "작업지시 상태", work_order.status와 같음)
 * @param currentStep 가장 최근에 기록된 공정. 없으면 null
 * @param reworkCount 재작업 횟수 = 2회차 이상인 공정 기록 수
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record VehicleResponse(
        String bodyNo,
        String spec,
        String planId,
        Integer planSeq,
        String status,
        OffsetDateTime registeredAt,
        OffsetDateTime completedAt,
        String currentStep,
        String currentPhase,
        boolean reworked,
        int reworkCount,
        boolean outOfOrder,
        List<StepResponse> steps) {

    public static VehicleResponse from(Vehicle v) {
        List<StepResponse> steps = v.steps().stream().map(StepResponse::from).toList();
        StepResponse last = steps.isEmpty() ? null : steps.getLast(); // 기록된 순서의 마지막
        int reworkCount = (int) steps.stream().filter(s -> s.round() > 1).count();
        return new VehicleResponse(v.bodyNo(), v.spec(), v.planId(), v.planSeq(),
                v.completed() ? "DONE" : "IN_PROGRESS",
                KstTime.of(v.registeredAt()), KstTime.of(v.completedAt()),
                last == null ? null : last.stepId(), last == null ? null : last.lastPhase(),
                v.reworked(), reworkCount, v.outOfOrder(), steps);
    }
}
