package com.sfaas3.team3.tracking.dto;

import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * 인터페이스 계약 3.5 `ontrack/v1/vehicle/event`. 받은 그대로 담는다(검사 전).
 * BODY_REGISTERED와 STEP이 같은 토픽으로 오므로 두 종류의 필드를 한 record에 둔다.
 * 숫자는 Integer로 둔다. 필드가 빠지면 0이 아니라 null이 되어 검사에서 잡힌다.
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class) // msgId ↔ "msg_id"
public record VehicleEventMessage(
        String msgId,
        String ts,
        String eventType,
        String bodyNo,
        // BODY_REGISTERED만
        String spec,
        String planId,
        Integer planSeq,
        // STEP만
        String stepId,
        String phase,
        String result,
        String ngCode) implements IncomingMessage {
}
