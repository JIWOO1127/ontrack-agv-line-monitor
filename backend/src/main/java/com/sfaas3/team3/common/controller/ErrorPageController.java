package com.sfaas3.team3.common.controller;

import com.sfaas3.team3.common.exception.ErrorCode;
import com.sfaas3.team3.common.exception.ErrorResponse;
import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.webmvc.error.ErrorController;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 서블릿 컨테이너가 넘기는 오류(/error)도 계약(interface.md §6) 형식으로 보낸다.
 * Controller 밖에서 난 오류(필터 예외, 컨테이너가 거부한 요청 등)는 GlobalExceptionHandler를 거치지 않고 여기로 온다.
 * ErrorController를 구현한 빈이 있으면 Spring Boot 기본 BasicErrorController({"timestamp","status","error"} 형식)는 쓰지 않는다.
 * 원인 메시지·예외는 응답에 넣지 않는다(서버 로그에만).
 */
@RestController
public class ErrorPageController implements ErrorController {

    @RequestMapping("/error")
    public ResponseEntity<ErrorResponse> error(HttpServletRequest request) {
        // 오류 없이 직접 부른 경우: 이 주소에 보여 줄 것이 없다.
        int status = request.getAttribute(RequestDispatcher.ERROR_STATUS_CODE) instanceof Integer code ? code : 404;
        ErrorCode errorCode = codeOf(status);
        if (errorCode == ErrorCode.INTERNAL_ERROR && status < 500) {
            status = 500;
        }
        return ResponseEntity.status(status).body(ErrorResponse.of(status, errorCode));
    }

    private static ErrorCode codeOf(int status) {
        return switch (status) {
            case 401 -> ErrorCode.UNAUTHENTICATED;
            case 403 -> ErrorCode.FORBIDDEN;
            case 404 -> ErrorCode.NOT_FOUND;
            case 405 -> ErrorCode.METHOD_NOT_ALLOWED;
            default -> status >= 400 && status < 500 ? ErrorCode.VALIDATION_ERROR : ErrorCode.INTERNAL_ERROR;
        };
    }
}
