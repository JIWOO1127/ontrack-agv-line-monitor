package com.sfaas3.team3.plan.domain;

/** 계획 상태. 이번 통합은 둘만 쓴다 (docs/api/plans.md §3). DONE·CANCELLED는 진행률·취소 기능과 함께 더한다. */
public enum PlanStatus {
    /** 검증·저장됨, 발행 전 */
    VALIDATED,
    /** 발행함 (MQTT plan/released) */
    RELEASED
}
