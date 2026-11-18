package com.sfaas3.team3.tracking.dto;

import java.util.Map;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * 인터페이스 계약 3.2 `ontrack/v1/equip/{equip_id}/data`. 받은 그대로 담는다(검사 전).
 * values의 키는 설비마다 다르다(설비 DAS 매핑). 키는 검사하지 않고, 값의 종류만 검사한다 (T3-47).
 * Jackson은 JSON 객체를 LinkedHashMap으로 읽으므로 보낸 키 순서가 남는다.
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record EquipDataMessage(
        String msgId,
        String ts,
        String equipId,
        Map<String, Object> values) implements IncomingMessage {
}
