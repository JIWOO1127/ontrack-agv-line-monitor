package com.sfaas3.team3.common.exception;

import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.MessageSourceResolvable;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/**
 * Controller·Service 예외를 하나의 ErrorResponse 형식으로 바꾼다 (AGENTS.md §5).
 * 응답에는 입력값(rejected value), SQL, 스택 트레이스를 넣지 않는다.
 * Security 필터의 401·403은 SecurityConfig가 같은 형식으로 쓴다.
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<ErrorResponse> handleBusiness(BusinessException e) {
        return respond(e.errorCode(), e.getMessage());
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ErrorResponse> handleBodyValidation(MethodArgumentNotValidException e) {
        String message = e.getBindingResult().getFieldErrors().stream()
                .map(FieldError::getField)
                .distinct()
                .sorted()
                .map(field -> field + ": " + e.getBindingResult().getFieldErrors(field).getFirst().getDefaultMessage())
                .collect(Collectors.joining(", "));
        return respond(ErrorCode.VALIDATION_ERROR, message.isEmpty() ? null : message);
    }

    @ExceptionHandler(HandlerMethodValidationException.class)
    public ResponseEntity<ErrorResponse> handleParameterValidation(HandlerMethodValidationException e) {
        String message = e.getAllErrors().stream()
                .map(MessageSourceResolvable::getDefaultMessage)
                .distinct()
                .sorted()
                .collect(Collectors.joining(", "));
        return respond(ErrorCode.VALIDATION_ERROR, message.isEmpty() ? null : message);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ErrorResponse> handleUnreadable(HttpMessageNotReadableException e) {
        return respond(ErrorCode.VALIDATION_ERROR, "요청 본문(JSON)을 읽을 수 없습니다.");
    }

    /** 쿼리 파라미터 타입 오류(예: page=abc, int 범위를 넘는 값). 입력값은 응답에 넣지 않는다. */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ErrorResponse> handleTypeMismatch(MethodArgumentTypeMismatchException e) {
        return respond(ErrorCode.VALIDATION_ERROR, e.getName() + ": 형식이 올바르지 않습니다.");
    }

    /**
     * 클라이언트가 이미 끊긴 비동기 응답(SSE 탭 닫기, 네트워크 끊김). 받을 사람이 없으므로 아무것도 쓰지 않는다.
     * 정상적인 상황이라 오류 로그도 남기지 않는다.
     */
    @ExceptionHandler(AsyncRequestNotUsableException.class)
    public void handleClientGone(AsyncRequestNotUsableException e) {
        // 응답을 쓸 수 없다
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorResponse> handleOther(Exception e) {
        // 404(없는 주소), 405(메서드) 같은 Spring MVC 표준 예외는 상태 코드를 그대로 쓴다.
        if (e instanceof org.springframework.web.ErrorResponse standard) {
            HttpStatusCode status = standard.getStatusCode();
            ErrorCode code = switch (status.value()) {
                case 404 -> ErrorCode.NOT_FOUND;
                case 405 -> ErrorCode.METHOD_NOT_ALLOWED;
                default -> status.is4xxClientError() ? ErrorCode.VALIDATION_ERROR : ErrorCode.INTERNAL_ERROR;
            };
            return ResponseEntity.status(status).body(new ErrorResponse(code.name(), code.defaultMessage()));
        }
        // 예상하지 못한 오류: 서버 로그에만 남기고 응답은 일반 문구.
        log.error("처리하지 못한 오류", e);
        return respond(ErrorCode.INTERNAL_ERROR, null);
    }

    static HttpStatus statusOf(ErrorCode code) {
        return switch (code) {
            case VALIDATION_ERROR -> HttpStatus.BAD_REQUEST;
            case INVALID_CREDENTIALS, ACCOUNT_DEACTIVATED, UNAUTHORIZED -> HttpStatus.UNAUTHORIZED;
            case FORBIDDEN, ADMIN_OPERATION_NOT_ALLOWED -> HttpStatus.FORBIDDEN;
            case USER_ALREADY_EXISTS, ADMIN_ALREADY_LOGGED_IN -> HttpStatus.CONFLICT;
            case USER_NOT_FOUND, NOT_FOUND -> HttpStatus.NOT_FOUND;
            case METHOD_NOT_ALLOWED -> HttpStatus.METHOD_NOT_ALLOWED;
            case INTERNAL_ERROR -> HttpStatus.INTERNAL_SERVER_ERROR;
        };
    }

    private static ResponseEntity<ErrorResponse> respond(ErrorCode code, String message) {
        return ResponseEntity.status(statusOf(code))
                .body(new ErrorResponse(code.name(), message == null ? code.defaultMessage() : message));
    }
}
