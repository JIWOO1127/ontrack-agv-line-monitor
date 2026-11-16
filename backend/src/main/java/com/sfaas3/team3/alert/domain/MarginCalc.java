package com.sfaas3.team3.alert.domain;

/**
 * 정지 권고 여유 계산에 쓴 값(초). 무한대는 Double.POSITIVE_INFINITY로 둔다(응답에서는 null).
 * 여유 = tFull − tClear, tFull = (BF 칸 수 − 점유 칸 수) × 택트 + tNext, tClear = max(etaAgv, etaCell) (계약 §4)
 *
 * @param tNext   다음 차가 M5를 나올 때까지 남은 시간. 라인에 차가 없으면 무한대
 * @param etaAgv  쉬는 차체 AGV가 BF에 오는 시간. 없으면 무한대 (decision D-056)
 * @param etaCell BF 맨 앞 차의 목적 셀이 받을 수 있게 되는 시간. 셀 고장이면 무한대
 */
public record MarginCalc(int bfOccupied, int bfCapacity, double takt, double tNext, double tFull, double tClear,
                         double etaAgv, double etaCell) {

    /** 여유(초). 무한대끼리 빼면 NaN이 되므로 따로 다룬다 */
    public double margin() {
        if (Double.isInfinite(tFull)) {
            return Double.POSITIVE_INFINITY; // 라인에 차가 없다: BF가 찰 일이 없다
        }
        if (Double.isInfinite(tClear)) {
            return Double.NEGATIVE_INFINITY; // 치울 방법이 없다: 언젠가 반드시 찬다
        }
        return tFull - tClear;
    }

    /** margin()과 같은 순서로 판단한다: T_full 무한대(안전)가 T_clear 무한대(위험)보다 먼저 (decision D-062) */
    public MarginState state() {
        if (Double.isInfinite(tFull)) {
            return MarginState.NO_RISK;
        }
        if (Double.isInfinite(tClear)) {
            return MarginState.CANNOT_CLEAR;
        }
        return MarginState.NUMBER;
    }
}
