package com.sfaas3.team3.tracking.dto;

import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * 인터페이스 계약 3.7 `ontrack/v1/fms/task`. 받은 그대로 담는다(검사 전).
 * plan_seq·spec·leg·block_cause·revision은 FMS가 보내는 추가 필드(T3-26). revision은 순서 판단에 꼭 쓴다.
 * FMS가 더 보내는 unit·ready·priority 등은 쓰지 않아 담지 않는다(모르는 필드는 무시).
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record FmsTaskMessage(
        String msgId,
        String ts,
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
        Long revision, // FMS가 시작 시각(밀리초)에서 시작해 13자리가 된다(#60). int로는 못 담는다
        Integer pickupEtaS) implements IncomingMessage { // BF 슬롯 해제(TO_DROPOFF)까지 남은 초. 없거나 null이면 모름 (T3-87)
}
