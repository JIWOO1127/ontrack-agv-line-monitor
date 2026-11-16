package com.sfaas3.team3.tracking.dto;

/** 메시지를 거부한 이유. 이유별로 개수를 센다. */
public enum RejectReason {
    /** JSON이 깨졌거나 필드 타입이 다름 (예: 숫자 자리에 글자) */
    MALFORMED,
    /** M8이 받지 않는 토픽 */
    UNKNOWN_TOPIC,
    /** 필수 필드가 없거나 null */
    MISSING_FIELD,
    /** 기준정보에 없는 ID (설비·구역·AGV·공정·사양) */
    UNKNOWN_ID,
    /** 정해진 코드 값이 아니거나 범위 밖, 시각 형식 오류 */
    INVALID_VALUE,
    /** ts가 수신 시각보다 허용 오차(5초) 넘게 미래. 보낸 PC 시계가 크게 틀렸다는 신호 (decision D-009) */
    FUTURE_TS
}
