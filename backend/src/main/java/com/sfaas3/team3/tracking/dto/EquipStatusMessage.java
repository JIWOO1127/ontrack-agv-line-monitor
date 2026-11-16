package com.sfaas3.team3.tracking.dto;

import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * 인터페이스 계약 3.1 `ontrack/v1/equip/{equip_id}/status`. 받은 그대로 담는다(검사 전).
 * state: RUN, IDLE, STOP, FAULT. 고장이면 alarm_code가 채워진다.
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record EquipStatusMessage(
        String msgId,
        String ts,
        String equipId,
        String state,
        String currentBodyNo,
        String alarmCode,
        String source) implements IncomingMessage {
}
