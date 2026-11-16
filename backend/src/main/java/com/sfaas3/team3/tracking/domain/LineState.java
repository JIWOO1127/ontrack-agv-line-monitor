package com.sfaas3.team3.tracking.domain;

import java.time.Instant;

/**
 * 메인 라인·BF 구역 하나의 현재 상태. 바뀌지 않는 값이다.
 *
 * @param state    RUN, STOP, BLOCKED는 메시지 값, COMM_LOST는 M8 판정
 * @param occupied 점유 칸 수. BF만 보내고 메인 라인은 null
 */
public record LineState(
        String zoneId,
        LineCondition state,
        Integer occupied,
        Integer capacity,
        String stopReason,
        Instant lastTs,
        Instant lastReceivedAt) {

    public LineState commLost() {
        return new LineState(zoneId, LineCondition.COMM_LOST, occupied, capacity, stopReason, lastTs, lastReceivedAt);
    }
}
