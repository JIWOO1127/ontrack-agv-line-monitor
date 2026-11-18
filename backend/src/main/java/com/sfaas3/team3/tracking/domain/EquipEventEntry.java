package com.sfaas3.team3.tracking.domain;

import java.time.Instant;

/**
 * 설비가 보낸 이벤트 한 건 (`equip/{id}/event`, 계약 3.3, T3-47).
 * EquipmentEvent(상태 변화 이력)와 다르다: 이 기록은 설비 상태를 바꾸지 않는다.
 * event_type에 없는 필드는 null이다.
 *
 * @param ts         이벤트 메시지의 ts. 목록은 이 순서로 놓는다
 * @param receivedAt 서버가 받은 시각
 */
public record EquipEventEntry(
        String msgId,
        String equipId,
        String eventType,
        String bodyNo,
        String result,
        String ngCode,
        String alarmCode,
        String kitCode,
        Integer qty,
        Integer stock,
        Instant ts,
        Instant receivedAt) {
}
