package com.sfaas3.team3.alert.service;

import com.sfaas3.team3.common.exception.BusinessException;
import com.sfaas3.team3.common.exception.ErrorCode;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;

/**
 * 조회 기간 from 포함 ~ to 제외 (T3-100 이력·원인 집계). 시각은 ISO-8601 오프셋 포함(2026-11-21T09:00:00+09:00, Z도 됨).
 * 값이 없거나 형식이 틀리거나 from ≥ to이거나 상한을 넘으면 400 VALIDATION_ERROR.
 */
record Period(Instant from, Instant to) {

    /** @param maxLabel 오류 문구에 쓸 상한 이름(예: "24시간") */
    static Period parse(String from, String to, Duration max, String maxLabel) {
        Instant start = instant("from", from);
        Instant end = instant("to", to);
        if (!start.isBefore(end)) {
            throw invalid("from은 to보다 앞이어야 합니다.");
        }
        if (Duration.between(start, end).compareTo(max) > 0) {
            throw invalid("조회 기간은 " + maxLabel + " 이하여야 합니다.");
        }
        return new Period(start, end);
    }

    private static Instant instant(String name, String value) {
        if (value == null || value.isBlank()) {
            throw invalid(name + "는 필수입니다. 예: 2026-11-21T09:00:00+09:00");
        }
        try {
            return OffsetDateTime.parse(value).toInstant(); // 오프셋이 없는 시각은 받지 않는다(시간대를 모름)
        } catch (DateTimeParseException e) {
            throw invalid(name + "는 오프셋을 포함한 ISO-8601 시각이어야 합니다. 예: 2026-11-21T09:00:00+09:00");
        }
    }

    private static BusinessException invalid(String message) {
        return new BusinessException(ErrorCode.VALIDATION_ERROR, message); // 입력값은 문구에 넣지 않는다
    }
}
