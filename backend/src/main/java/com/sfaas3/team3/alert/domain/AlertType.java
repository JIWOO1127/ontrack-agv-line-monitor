package com.sfaas3.team3.alert.domain;

/** 경보·권고 종류 (docs/api/alerts.md) */
public enum AlertType {
    /** 메인 라인 정지 권고 (S09, 계약 §4 "정지 권고 규칙") */
    LINE_STOP_RISK,
    /** 검사 라인 대기 정지 권고 (S17). 기준값이 정해지기 전이라 아직 계산하지 않는다 */
    INSPECTION_IDLE,
    /** 라인 상태 BLOCKED (B15) */
    LINE_BLOCKED,
    /** 설비 고장 (B07) */
    EQUIP_FAULT,
    /** 통신 끊김: 설비·구역·AGV (B07) */
    COMM_LOST,
    /** 인버터 트립 (B07). 지금은 인버터 설비의 FAULT로 판단한다 (decision D-059) */
    INV_TRIP,
    /** AGV 진행 없음 (T3-75). 작업 중인 AGV가 판정 시간 동안 서 있음. WARNING */
    AGV_STALLED
}
