package com.sfaas3.team3.tracking.service;

import com.sfaas3.team3.tracking.dto.RejectReason;

/**
 * 메시지 하나를 처리한 결과.
 *
 * @param reason 거부했을 때만 이유가 있고, 나머지는 null
 */
public record HandleResult(Status status, RejectReason reason) {

    public enum Status { ACCEPTED, DUPLICATE, REJECTED }

    public static HandleResult accepted() {
        return new HandleResult(Status.ACCEPTED, null);
    }

    public static HandleResult duplicate() {
        return new HandleResult(Status.DUPLICATE, null);
    }

    public static HandleResult rejected(RejectReason reason) {
        return new HandleResult(Status.REJECTED, reason);
    }
}
