package com.sfaas3.team3.tracking.domain;

import java.time.Instant;
import java.util.Set;

/**
 * FMS 운반 작업(task)의 현재 모습 (계약 3.7, T3-26). 값이 바뀌지 않는 record라 CurrentStateStore에 그대로 둔다.
 *
 * @param taskId     FMS가 정한 ID = AGV state의 orderId (계약 3.9). OnTrack은 쪼개 쓰지 않는다
 * @param revision   FMS가 바꿀 때마다 올리는 번호. 작거나 같은 것이 오면 반영하지 않는다
 * @param ts         마지막으로 반영한 fms/task의 시각(FMS 시계)
 * @param receivedAt 그 메시지를 받은 서버 시각. 끝난 task 보관 시간을 이것으로 잰다
 * @param pickupEtaS BF 픽업 task가 TO_DROPOFF(슬롯 해제)로 바뀌기까지 남은 초. null이면 모름 (T3-87).
 *                   0이어도 픽업 완료가 아니다. 메모리에만 두고 DB에는 저장하지 않는다(재시작 뒤 null)
 */
public record FmsTask(
        String taskId,
        String type,
        String status,
        String bodyNo,
        String planId,
        Integer planSeq,
        String spec,
        Integer leg,
        String fromStation,
        String toStation,
        String kitCode,
        Integer qty,
        String agvId,
        Integer etaS,
        String blockCause,
        long revision,
        Instant ts,
        Instant receivedAt,
        Integer pickupEtaS) {

    /** pickup_eta_s 추가 전 호출부(DB 복원 등)와의 호환 생성자. pickupEtaS는 모름(null). */
    public FmsTask(String taskId, String type, String status, String bodyNo, String planId, Integer planSeq,
                   String spec, Integer leg, String fromStation, String toStation, String kitCode, Integer qty,
                   String agvId, Integer etaS, String blockCause, long revision, Instant ts, Instant receivedAt) {
        this(taskId, type, status, bodyNo, planId, planSeq, spec, leg, fromStation, toStation, kitCode, qty,
                agvId, etaS, blockCause, revision, ts, receivedAt, null);
    }

    /** KIT_SUPPLY 필드 추가 전 호출부와의 호환 생성자. */
    public FmsTask(String taskId, String type, String status, String bodyNo, String planId, Integer planSeq,
                   String spec, Integer leg, String fromStation, String toStation, String agvId, Integer etaS,
                   String blockCause, long revision, Instant ts, Instant receivedAt) {
        this(taskId, type, status, bodyNo, planId, planSeq, spec, leg, fromStation, toStation, null, null,
                agvId, etaS, blockCause, revision, ts, receivedAt);
    }

    /** 끝난 상태 (공통 코드 "운송 작업 상태"). 이 상태가 되면 보관 시간이 지난 뒤 메모리에서 뺀다 */
    public static final Set<String> FINISHED = Set.of("COMPLETED", "CANCELLED", "FAILED");

    public boolean finished() {
        return FINISHED.contains(status);
    }
}
