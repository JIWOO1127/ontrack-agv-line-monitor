package com.sfaas3.team3.tracking.dto;

import com.sfaas3.team3.tracking.domain.FmsTask;
import com.sfaas3.team3.tracking.domain.TaskAssignment;
import java.time.Instant;
import java.time.OffsetDateTime;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * FMS task 1건. 목록 항목 = 상세 = /topic/tasks 메시지 (docs/api/tracking.md "task", T3-26).
 * fms/task(현재 상태)와 fms/assignment(마지막 배정)를 합친 모양이다.
 *
 * @param assignment 마지막 배정. 받은 적 없으면 null
 * @param updatedAt  반영한 마지막 메시지(task 또는 배정)의 시각(FMS 시계)
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record TaskResponse(
        String taskId,
        String type,
        String status,
        String bodyNo,
        String planId,
        Integer planSeq,
        String spec,
        Integer leg,
        String fromStation,
        String toStation,
        String agvId,
        Integer etaS,
        String blockCause,
        long revision,
        AssignmentResponse assignment,
        OffsetDateTime updatedAt) {

    /** 배정 정보 (계약 3.8). reason: NEAREST, REASSIGN_CELL_FAULT, REASSIGN_AGV_LOST, REASSIGN_AGV_STALLED, MANUAL */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record AssignmentResponse(String agvId, String prevAgvId, String reason, String detail,
                                     OffsetDateTime assignedAt) {
    }

    /** @param a 마지막 배정. 없으면 null */
    public static TaskResponse from(FmsTask t, TaskAssignment a) {
        Instant updated = a != null && a.ts().isAfter(t.ts()) ? a.ts() : t.ts();
        return new TaskResponse(t.taskId(), t.type(), t.status(), t.bodyNo(), t.planId(), t.planSeq(), t.spec(),
                t.leg(), t.fromStation(), t.toStation(), t.agvId(), t.etaS(), t.blockCause(), t.revision(),
                a == null ? null : new AssignmentResponse(a.agvId(), a.prevAgvId(), a.reason(), a.detail(),
                        KstTime.of(a.ts())),
                KstTime.of(updated));
    }
}
