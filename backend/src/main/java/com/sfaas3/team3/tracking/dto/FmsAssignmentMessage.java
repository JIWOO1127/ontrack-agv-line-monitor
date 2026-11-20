package com.sfaas3.team3.tracking.dto;

import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * 인터페이스 계약 3.8 `ontrack/v1/fms/assignment`. 배정·재배정 이유를 화면에 보여 주기 위한 메시지.
 * reason: NEAREST, REASSIGN_CELL_FAULT, REASSIGN_AGV_LOST, REASSIGN_AGV_STALLED, MANUAL.
 * FMS는 fms/task보다 이 메시지를 먼저 보낼 수 있다 (FmsMqttHandler.afterChange).
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record FmsAssignmentMessage(
        String msgId,
        String ts,
        String taskId,
        String agvId,
        String prevAgvId,
        String reason,
        String detail) implements IncomingMessage {
}
