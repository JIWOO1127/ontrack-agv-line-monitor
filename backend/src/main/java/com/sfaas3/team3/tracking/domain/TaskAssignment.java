package com.sfaas3.team3.tracking.domain;

import java.time.Instant;

/**
 * task의 마지막 배정 (계약 3.8, T3-26). task와 따로 둔다: FMS가 배정을 task보다 먼저 보낼 수 있어서다.
 *
 * @param msgId 받은 메시지 ID. 재시작 복구 때 중복 기억에 다시 넣는다
 * @param ts    배정 메시지의 시각(FMS 시계). 더 옛 시각의 배정이 늦게 오면 반영하지 않는다
 */
public record TaskAssignment(
        String msgId,
        String taskId,
        String agvId,
        String prevAgvId,
        String reason,
        String detail,
        Instant ts,
        Instant receivedAt) {
}
