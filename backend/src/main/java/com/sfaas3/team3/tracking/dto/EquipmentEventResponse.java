package com.sfaas3.team3.tracking.dto;

import com.sfaas3.team3.tracking.domain.EquipmentEvent;
import java.time.OffsetDateTime;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/** 설비 상태가 바뀐 기록 한 건. from이 null이면 처음 받은 상태 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record EquipmentEventResponse(String from, String to, OffsetDateTime at, String alarmCode) {

    static EquipmentEventResponse from(EquipmentEvent e) {
        return new EquipmentEventResponse(e.from() == null ? null : e.from().name(), e.to().name(),
                KstTime.of(e.at()), e.alarmCode());
    }
}
