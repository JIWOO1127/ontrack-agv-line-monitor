package com.sfaas3.team3.alert.domain;

/**
 * 정지 위험 결정 원인 (T3-100). 매초 계산에서 T_clear = max(etaAgv, etaCell)를 정한 쪽의 원인 하나.
 * etaCell ≥ etaAgv면 셀 쪽, 아니면 AGV 쪽. T_clear가 0이면 결정 원인이 없다(null). 판단 기준표는 docs/api/alerts.md.
 */
public enum LineStopCause {
    /** 셀 쪽: 고른 목적 셀에 작업 중인 차가 있다 */
    CELL_FULL,
    /** 셀 쪽: 목적 셀을 모두 못 쓰고 그중 고장·통신 끊김 설비가 있다 */
    CELL_FAULT,
    /** 셀 쪽: 셀에 도착한 차가 키트를 기다린다(T3-93) */
    KIT_SHORTAGE,
    /** AGV 쪽: 오는 AGV가 늦거나 쉬는 차체 AGV가 멀거나 없다(작업 중·충전 필요) */
    AGV_SHORTAGE,
    /**
     * AGV 쪽: 진행 없음(열린 AGV_STALLED, T3-75)이 원인. BF 픽업 담당 AGV가 진행 없음으로 무효이거나, 진행 없음으로 뺀
     * 차체 AGV가 실제로 계산에 쓴 AGV보다 BF까지 더 가까웠다. 유한·무한 관계없이
     */
    AGV_STALLED,
    /** AGV 쪽: 통신 끊김이 원인. 담당 AGV가 통신 끊김으로 무효이거나, 끊긴 차체 AGV가 계산에 쓴 AGV보다 더 가까웠다 */
    AGV_COMM_LOST,
    /** AGV 쪽: 올 AGV가 없는데(무한대) 모르는 AGV가 섞여 확정할 수 없다 */
    UNKNOWN
}
