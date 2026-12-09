package com.sfaas3.team3.tracking.service;

/**
 * 상태 표(equipment_state, line_state, agv_state, equipment_event)를 쓰는 방식 (#1 계획 PR2, D36).
 * 설정 값 연결은 2-d 에서 한다. 실행 중에는 바꾸지 않는다.
 */
public enum StateWriteMode {
    /** 메시지마다 바로 저장한다(지금 방식, D-041). 기본값 */
    IMMEDIATE,
    /** 메모리에 반영하고 바뀜만 표시한다. 저장 스레드가 주기마다 꺼내 한 번에 쓴다(2-c) */
    BATCH
}
