package com.sfaas3.team3.tracking.dto;

/**
 * 받은 메시지가 검사를 통과하지 못했다. TrackingService가 잡아서 개수를 세고 로그를 남긴다.
 */
public class RejectedMessageException extends RuntimeException {

    private final RejectReason reason;

    public RejectedMessageException(RejectReason reason, String detail) {
        super(reason + ": " + detail);
        this.reason = reason;
    }

    public RejectReason reason() {
        return reason;
    }
}
