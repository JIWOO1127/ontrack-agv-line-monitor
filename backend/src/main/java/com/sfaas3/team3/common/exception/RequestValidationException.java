package com.sfaas3.team3.common.exception;

import com.sfaas3.team3.common.exception.ErrorResponse.ErrorDetail;

/** 자동 요청 검증으로 표현할 수 없는 단일 필드 오류. */
public class RequestValidationException extends RuntimeException {

    private final ErrorDetail detail;

    public RequestValidationException(String field, String reason) {
        super(reason);
        this.detail = new ErrorDetail(field, reason);
    }

    public ErrorDetail detail() {
        return detail;
    }
}
