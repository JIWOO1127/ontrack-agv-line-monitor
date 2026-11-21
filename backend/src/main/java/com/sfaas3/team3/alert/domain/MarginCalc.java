package com.sfaas3.team3.alert.domain;

/**
 * 정지 권고 여유 계산에 쓴 값(초). 무한대는 Double.POSITIVE_INFINITY로 둔다(응답에서는 null).
 * 여유 = tFull − tClear, tFull = (BF 칸 수 − 점유 칸 수) × 택트 + tNext, tClear = max(etaAgv, etaCell) (계약 §4)
 * tFull은 BF가 꽉 차는 시점이 아니라 다음 차체가 못 들어가는(입고 차단) 시점이다. 꽉 차는 시점은 tBfFull() (T3-87)
 *
 * @param tNext      다음 차가 M5를 나올 때까지 남은 시간. 라인에 차가 없으면 무한대
 * @param etaAgv     BF 픽업 담당 AGV의 슬롯 해제 ETA, 없으면 쉬는 차체 AGV가 BF에 오는 시간. 없으면 무한대
 *                   (decision D-056, T3-87)
 * @param etaCell    BF 맨 앞 차의 목적 셀이 받을 수 있게 되는 시간. 셀 고장이면 무한대(확정)
 * @param agvUnknown etaAgv가 무한대일 때 모르는 AGV(통신 끊김·받은 적 없음·작업 여부 모름·위치 모름·담당 ETA 무효)가
 *                   섞였는지. 섞였으면 "올 AGV가 없다"를 확정할 수 없다 (T3-87 4번)
 * @param cellUnknown etaCell이 무한대일 때 모르는 셀(결품인데 키트 공급 ETA가 무효)이 섞였는지.
 *                    섞였으면 "목적 셀을 못 쓴다"를 확정할 수 없다 (T3-93)
 * @param primaryCause 결정 원인(T3-100). T_clear가 0이면 null. calc jsonb의 primary_cause
 * @param worst      이 계산 값을 가진 경보의 가장 위험했던 순간(T3-100, calc jsonb의 worst). 계산기는 null로 만들고
 *                   판정기(LineStopRiskJudge)가 경보마다 채운다. 아직 없으면 null
 */
public record MarginCalc(int bfOccupied, int bfCapacity, double takt, double tNext, double tFull, double tClear,
                         double etaAgv, double etaCell, boolean agvUnknown, boolean cellUnknown,
                         LineStopCause primaryCause, WorstMoment worst) {

    /** 계산기가 만드는 모양: 가장 위험했던 순간은 아직 없다 */
    public MarginCalc(int bfOccupied, int bfCapacity, double takt, double tNext, double tFull, double tClear,
                      double etaAgv, double etaCell, boolean agvUnknown, boolean cellUnknown,
                      LineStopCause primaryCause) {
        this(bfOccupied, bfCapacity, takt, tNext, tFull, tClear, etaAgv, etaCell, agvUnknown, cellUnknown,
                primaryCause, null);
    }

    /** 결정 원인 추가 전 호출부(시험·예전 저장 값)와의 호환 생성자. 결정 원인 없음 */
    public MarginCalc(int bfOccupied, int bfCapacity, double takt, double tNext, double tFull, double tClear,
                      double etaAgv, double etaCell, boolean agvUnknown, boolean cellUnknown) {
        this(bfOccupied, bfCapacity, takt, tNext, tFull, tClear, etaAgv, etaCell, agvUnknown, cellUnknown, null);
    }

    /** 가장 위험했던 순간만 바꾼 복사본 */
    public MarginCalc withWorst(WorstMoment newWorst) {
        return new MarginCalc(bfOccupied, bfCapacity, takt, tNext, tFull, tClear, etaAgv, etaCell, agvUnknown,
                cellUnknown, primaryCause, newWorst);
    }

    /** 셀 쪽 모름 추가 전 호출부(시험·예전 저장 값)와의 호환 생성자. 셀 쪽 모름 없음 */
    public MarginCalc(int bfOccupied, int bfCapacity, double takt, double tNext, double tFull, double tClear,
                      double etaAgv, double etaCell, boolean agvUnknown) {
        this(bfOccupied, bfCapacity, takt, tNext, tFull, tClear, etaAgv, etaCell, agvUnknown, false);
    }

    /** 모름 표시 추가 전 호출부(시험·예전 저장 값)와의 호환 생성자. 모름 없음 */
    public MarginCalc(int bfOccupied, int bfCapacity, double takt, double tNext, double tFull, double tClear,
                      double etaAgv, double etaCell) {
        this(bfOccupied, bfCapacity, takt, tNext, tFull, tClear, etaAgv, etaCell, false, false);
    }

    /** 여유(초). 무한대끼리 빼면 NaN이 되므로 따로 다룬다. UNKNOWN도 숫자가 없어 음의 무한대다(단계는 판정기가 정한다) */
    public double margin() {
        if (Double.isInfinite(tFull)) {
            return Double.POSITIVE_INFINITY; // 라인에 차가 없다: BF가 찰 일이 없다
        }
        if (Double.isInfinite(tClear)) {
            return Double.NEGATIVE_INFINITY; // 치울 방법이 없거나 모른다
        }
        return tFull - tClear;
    }

    /**
     * BF가 물리적으로 꽉 차는 시점(초). tFull(다음 차체가 BF에 못 들어가는 입고 차단 시점)보다 택트 하나 이르다.
     * 여유는 tFull로 계산한다(메인 라인은 입고가 막힐 때 선다). 화면 표시용 (T3-87 3번).
     * 빈 칸이 없으면 0(이미 꽉 참), 빈 칸이 있는데 다음 차가 없으면(tNext 무한대) 무한대.
     */
    public double tBfFull() {
        int free = Math.max(0, bfCapacity - bfOccupied);
        return free == 0 ? 0 : (free - 1) * takt + tNext;
    }

    /**
     * margin()과 같은 순서로 판단한다: T_full 무한대(안전)가 T_clear 무한대보다 먼저 (decision D-062).
     * T_clear 무한대는 확정 근거가 먼저다: 한쪽이라도 모름 없이 무한대면 CANNOT_CLEAR
     * (셀이 모두 확정적으로 못 쓰면 AGV를 몰라도, 올 AGV가 확정적으로 없으면 셀을 몰라도).
     * 무한대인 쪽이 모두 모름이면 UNKNOWN (AGV 쪽 T3-87 4번, 셀 쪽 T3-93 결품 공급 ETA 무효).
     */
    public MarginState state() {
        if (Double.isInfinite(tFull)) {
            return MarginState.NO_RISK;
        }
        if (!Double.isInfinite(tClear)) {
            return MarginState.NUMBER;
        }
        boolean agvConfirmed = Double.isInfinite(etaAgv) && !agvUnknown;    // 올 AGV가 확정적으로 없다
        boolean cellConfirmed = Double.isInfinite(etaCell) && !cellUnknown; // 내려놓을 셀이 확정적으로 없다
        return agvConfirmed || cellConfirmed ? MarginState.CANNOT_CLEAR : MarginState.UNKNOWN;
    }
}
