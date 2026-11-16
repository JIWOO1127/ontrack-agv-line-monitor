package com.sfaas3.team3.tracking.domain;

import java.time.Instant;

/**
 * 받은 차량 이벤트 1건(BODY_REGISTERED 또는 STEP). work_order_event 표와 1:1.
 * 재시작 복구는 이 기록을 받은 순서대로 다시 적용해 차량 상태를 만든다 (decision D-043).
 *
 * @param round      STEP만. M8이 계산한 회차 (등록은 null)
 * @param ts         보낸 쪽이 적은 시각 (일이 일어난 시각)
 * @param receivedAt M8이 받은 시각
 */
public record WorkOrderEvent(
        String msgId,
        String eventType,
        String bodyNo,
        String spec,
        String planId,
        Integer planSeq,
        String stepId,
        String phase,
        Integer round,
        String result,
        String ngCode,
        Instant ts,
        Instant receivedAt) {

    public static final String BODY_REGISTERED = "BODY_REGISTERED";
    public static final String STEP = "STEP";

    public static WorkOrderEvent registered(String msgId, String bodyNo, String spec, String planId, Integer planSeq,
                                            Instant ts, Instant receivedAt) {
        return new WorkOrderEvent(msgId, BODY_REGISTERED, bodyNo, spec, planId, planSeq,
                null, null, null, null, null, ts, receivedAt);
    }

    public static WorkOrderEvent step(String msgId, String bodyNo, String stepId, String phase, int round,
                                      String result, String ngCode, Instant ts, Instant receivedAt) {
        return new WorkOrderEvent(msgId, STEP, bodyNo, null, null, null,
                stepId, phase, round, result, ngCode, ts, receivedAt);
    }

    public boolean isStep() {
        return STEP.equals(eventType);
    }
}
