package com.sfaas3.team3.tracking.domain;

/**
 * 설비 상태. 앞의 4개는 메시지로 오고(인터페이스 계약 3.1), COMM_LOST는 M8이 판정한다.
 */
public enum EquipState {
    RUN,
    IDLE,
    STOP,
    FAULT,
    /** status가 5초 동안 안 옴. 실제 상태를 모른다 (인터페이스 계약 2장) */
    COMM_LOST
}
