package com.sfaas3.team3.fms.task.domain;

/** `fms/task` 의 type(interface.md §3.7). 충전(CHARGE)은 아직 없다. */
public enum TaskType {
    /** 차체 운반(BF → 셀 → 검사). 차 1대당 leg 1·2 두 건 */
    BODY_TRANSFER,
    /** 키트 공급(키팅대 → 셀 남쪽 도킹). 부품 AGV 가 맡는다 */
    KIT_SUPPLY
}
