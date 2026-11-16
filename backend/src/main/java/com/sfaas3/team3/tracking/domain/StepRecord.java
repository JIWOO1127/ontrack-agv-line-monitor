package com.sfaas3.team3.tracking.domain;

import java.time.Instant;

/**
 * 차량 한 대가 공정 하나를 한 번(회차) 지나간 기록. 바뀌지 않는 값이고, 바꿀 때는 새로 만든다.
 * 시각은 모두 메시지의 ts(일이 일어난 시각)다. 도착 순서가 아니다 (decision D-008).
 *
 * @param round      회차. 처음 1, NG 뒤 재작업이면 2
 * @param outOfOrder 순서 이상. START가 있어야 하는 공정에서 START 없이 END가 오는 등
 */
public record StepRecord(
        String stepId,
        int round,
        Instant arrivedAt,
        Instant startedAt,
        Instant endedAt,
        String result,
        String ngCode,
        boolean outOfOrder) {

    public static StepRecord arrived(String stepId, int round, Instant ts) {
        return new StepRecord(stepId, round, ts, null, null, null, null, false);
    }

    public static StepRecord started(String stepId, int round, Instant ts, boolean outOfOrder) {
        return new StepRecord(stepId, round, null, ts, null, null, null, outOfOrder);
    }

    public static StepRecord endedOnly(String stepId, int round, Instant ts, String result, String ngCode) {
        return new StepRecord(stepId, round, null, null, ts, result, ngCode, true);
    }

    /** START보다 늦게 도착한 ARRIVE. 도착 순서가 틀렸으므로 순서 이상으로 표시한다. */
    public StepRecord withLateArrive(Instant ts) {
        return new StepRecord(stepId, round, ts, startedAt, endedAt, result, ngCode, true);
    }

    public StepRecord withStart(Instant ts) {
        return new StepRecord(stepId, round, arrivedAt, ts, endedAt, result, ngCode, outOfOrder);
    }

    public StepRecord withEnd(Instant ts, String result, String ngCode, boolean outOfOrder) {
        return new StepRecord(stepId, round, arrivedAt, startedAt, ts, result, ngCode,
                this.outOfOrder || outOfOrder);
    }
}
