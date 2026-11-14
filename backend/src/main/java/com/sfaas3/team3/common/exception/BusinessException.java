package com.sfaas3.team3.common.exception;

/** Service가 업무 규칙 위반을 알릴 때 던진다. 응답 변환은 GlobalExceptionHandler가 한다. */
public class BusinessException extends RuntimeException {

    private final ErrorCode errorCode;

    public BusinessException(ErrorCode errorCode) {
        this(errorCode, errorCode.defaultMessage());
    }

    /** message는 그대로 응답에 나간다. 입력값(특히 비밀번호)을 넣지 않는다. */
    public BusinessException(ErrorCode errorCode, String message) {
        super(message);
        this.errorCode = errorCode;
    }

    public ErrorCode errorCode() {
        return errorCode;
    }
}
