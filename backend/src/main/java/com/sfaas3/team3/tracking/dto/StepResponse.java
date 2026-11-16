package com.sfaas3.team3.tracking.dto;

import com.sfaas3.team3.tracking.domain.StepRecord;
import java.time.OffsetDateTime;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/** 차량이 공정 하나를 한 번(회차) 지나간 기록. 시각은 메시지에 적힌 시각 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record StepResponse(
        String stepId,
        int round,
        OffsetDateTime arrivedAt,
        OffsetDateTime startedAt,
        OffsetDateTime endedAt,
        String result,
        String ngCode,
        boolean outOfOrder) {

    static StepResponse from(StepRecord r) {
        return new StepResponse(r.stepId(), r.round(), KstTime.of(r.arrivedAt()), KstTime.of(r.startedAt()),
                KstTime.of(r.endedAt()), r.result(), r.ngCode(), r.outOfOrder());
    }

    /** 이 기록에서 값이 있는 가장 뒤 단계 (END > START > ARRIVE) */
    String lastPhase() {
        if (endedAt != null) {
            return "END";
        }
        return startedAt != null ? "START" : "ARRIVE";
    }
}
