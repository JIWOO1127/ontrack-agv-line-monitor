package com.sfaas3.team3.tracking.dto;

import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * 인터페이스 계약 3.3 `ontrack/v1/equip/{equip_id}/event`. 받은 그대로 담는다(검사 전).
 * event_type마다 쓰는 필드가 다르고, 안 쓰는 필드는 null이다 (계약 3.3 표, T3-47).
 *
 * @param qty   KIT_SUPPLIED: 이번에 보충한 수량
 * @param stock KIT_CONSUMED·KIT_SUPPLIED: 사용·보충한 뒤 그 셀에 남은 키트 수
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record EquipEventMessage(
        String msgId,
        String ts,
        String equipId,
        String eventType,
        String bodyNo,
        String result,
        String ngCode,
        String alarmCode,
        String kitCode,
        Integer qty,
        Integer stock) implements IncomingMessage {
}
