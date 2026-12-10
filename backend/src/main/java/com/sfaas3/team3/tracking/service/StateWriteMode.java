package com.sfaas3.team3.tracking.service;

/**
 * 상태 표(equipment_state, line_state, agv_state, equipment_event)를 쓰는 방식 (#1 계획 PR2, D36).
 * 설정 ontrack.tracking.state-write-mode 로 고른다(2-d). 실행 중에는 바꾸지 않는다.
 */
public enum StateWriteMode {
    /** 메시지마다 바로 저장한다(지금 방식, D-041). 기본값 */
    IMMEDIATE,
    /** 메모리에 반영하고 바뀜만 표시한다. 저장 스레드가 주기마다 꺼내 한 번에 쓴다(2-c) */
    BATCH;

    /**
     * 설정 값 → 방식. 정확히 immediate 또는 batch 만 받는다(대문자, 빈 값도 거부).
     * 다른 값이면 예외: 빈 생성이 실패해 앱이 시작하지 않는다(오타로 조용히 기본값이 되지 않게)
     */
    public static StateWriteMode fromConfig(String value) {
        for (StateWriteMode mode : values()) {
            if (mode.configValue().equals(value)) {
                return mode;
            }
        }
        throw new IllegalArgumentException(
                "ontrack.tracking.state-write-mode 는 immediate 또는 batch 여야 한다: '" + value + "'");
    }

    /** 설정과 요약 로그(state_write_mode=)에 쓰는 값 */
    public String configValue() {
        return name().toLowerCase(java.util.Locale.ROOT);
    }
}
