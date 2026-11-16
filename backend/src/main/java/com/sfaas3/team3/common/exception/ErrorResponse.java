package com.sfaas3.team3.common.exception;

import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.List;

/**
 * 모든 REST 오류 응답의 한 가지 형식(interface.md §6, AGENTS.md §5).
 * {"status":400,"code":"VALIDATION_ERROR","message":"...","errors":[{"field":"employee_no","reason":"..."}],"ts":"...+09:00"}
 * errors는 입력 검증에서만 채우고, 그 밖에는 빈 배열이다. ts는 응답 시각(ISO-8601, +09:00).
 * 비밀번호, 입력값, 내부 예외 메시지, 스택 트레이스는 넣지 않는다.
 */
public record ErrorResponse(int status, String code, String message, List<Detail> errors, String ts) {

    private static final ZoneId KST = ZoneId.of("Asia/Seoul");

    public sealed interface Detail permits ErrorDetail, RowErrorDetail {
    }

    /** 입력 검증 오류 한 건. field는 요청 JSON·쿼리 파라미터 이름(snake_case). */
    public record ErrorDetail(String field, String reason) implements Detail {
    }

    /** 파일 검증 오류 한 건. 특정 행과 관계없는 오류에서는 row를 null로 반환한다. */
    public record RowErrorDetail(Integer row, String field, String reason) implements Detail {
    }

    public static ErrorResponse of(int status, ErrorCode code, String message, List<? extends Detail> errors) {
        String ts = ZonedDateTime.now(KST).truncatedTo(ChronoUnit.MILLIS).toOffsetDateTime()
                .format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
        return new ErrorResponse(status, code.name(), message == null ? code.defaultMessage() : message,
                List.copyOf(errors), ts);
    }

    public static ErrorResponse of(int status, ErrorCode code) {
        return of(status, code, null, List.of());
    }
}
