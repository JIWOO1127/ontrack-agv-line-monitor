package com.sfaas3.team3.common.exception;

/**
 * 오류 코드와 기본 메시지. HTTP 상태 코드는 GlobalExceptionHandler가 정한다(Service가 HTTP를 모르게).
 * 메시지에는 입력값, SQL, 내부 예외 내용을 넣지 않는다.
 */
public enum ErrorCode {
    VALIDATION_ERROR("요청 값이 올바르지 않습니다."),
    INVALID_CREDENTIALS("사번 또는 비밀번호가 올바르지 않습니다."),
    ACCOUNT_DEACTIVATED("비활성화 된 계정입니다."),
    UNAUTHENTICATED("인증이 필요합니다."),
    FORBIDDEN("권한이 없습니다."),
    USER_ALREADY_EXISTS("이미 등록된 사번입니다."),
    ADMIN_ALREADY_LOGGED_IN("이미 다른 브라우저에서 로그인 중입니다. 기존 브라우저에서 로그아웃한 뒤 다시 시도해 주세요."),
    USER_NOT_FOUND("사용자를 찾을 수 없습니다."),
    ADMIN_OPERATION_NOT_ALLOWED("관리자 계정에는 이 작업을 할 수 없습니다."),
    NOT_FOUND("요청한 주소가 없습니다."),
    CONFLICT("이미 처리된 요청입니다."),
    PLAN_INVALID("투입 계획 파일이 올바르지 않습니다."),
    METHOD_NOT_ALLOWED("허용되지 않은 요청 방식입니다."),
    NOT_IMPLEMENTED("아직 사용할 수 없는 기능입니다."),
    MQTT_UNAVAILABLE("MQTT 발행을 확인하지 못했습니다."),
    AI_UNAVAILABLE("AI 해석을 만들지 못했습니다."),
    PAYLOAD_TOO_LARGE("업로드 파일은 5 MiB(5,242,880바이트) 이하여야 합니다."),
    INTERNAL_ERROR("서버 오류가 발생했습니다.");

    private final String defaultMessage;

    ErrorCode(String defaultMessage) {
        this.defaultMessage = defaultMessage;
    }

    public String defaultMessage() {
        return defaultMessage;
    }
}
