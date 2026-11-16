package com.sfaas3.team3.tracking.dto;

import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * 인터페이스 계약 3.4 `ontrack/v1/line/{zone_id}/status`. 받은 그대로 담는다(검사 전).
 * state: RUN, STOP, BLOCKED. BF는 점유 칸 수(occupied)와 칸 수(capacity)도 보낸다.
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record LineStatusMessage(
        String msgId,
        String ts,
        String zoneId,
        String state,
        Integer occupied,
        Integer capacity,
        String stopReason) implements IncomingMessage {
}
