package com.sfaas3.team3.tracking.domain;

/**
 * 라인·BF 구역 상태. 앞의 3개는 메시지로 오고(인터페이스 계약 3.4), COMM_LOST는 M8이 판정한다.
 */
public enum LineCondition {
    RUN,
    STOP,
    BLOCKED,
    /** line/{zone_id}/status가 통신 끊김 판정 시간 동안 안 옴 (decision D-032) */
    COMM_LOST
}
