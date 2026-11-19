package com.sfaas3.team3.fms.charge.domain;

/**
 * AGV 충전 상태. 통신 상태·task 상태와 따로 관리한다(T3-44).
 *
 * <p>{@link #NEEDED} 는 배터리가 충전 진입 기준 이하라 충전이 필요한 상태이고, 나머지(WAITING·MOVING·CHARGING)는
 * 충전기 점유와 위치로 바뀐다. 배터리 수치만으로 풀리는 것은 NEEDED(완료 기준 이상)와 CHARGING(완료 기준 이상)뿐이다.
 */
public enum ChargeState {
    /** 충전과 관계없다. */
    NONE,
    /** 충전이 필요하다(충전기를 아직 못 잡았거나 task 를 끝내는 중). */
    NEEDED,
    /** 충전기가 모두 차서 현재 위치에서 기다린다. */
    WAITING,
    /** 충전기를 잡고 충전소로 가는 중. */
    MOVING,
    /** 충전기에 서서 충전 중. */
    CHARGING;

    /** 새 일반 task 를 맡을 수 없는 상태인가. */
    public boolean excludesGeneralWork() {
        return this != NONE;
    }
}
