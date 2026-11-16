package com.sfaas3.team3.tracking.domain;

import java.time.Instant;

/**
 * 설비 상태가 바뀐 기록. 같은 상태가 계속 오면 만들지 않는다 (decision D-011).
 * 3단계에서 equipment_event 표에 저장한다.
 *
 * @param from 이전 상태. 처음 받은 상태면 null
 * @param at   메시지로 바뀌면 그 메시지의 ts, 통신 끊김이면 M8이 판정한 시각
 */
public record EquipmentEvent(String equipId, EquipState from, EquipState to, Instant at, String alarmCode) {
}
