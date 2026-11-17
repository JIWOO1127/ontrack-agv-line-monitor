package com.sfaas3.team3.masterdata.dto;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;

/** 응답 시각 표기: ISO-8601, +09:00, 밀리초까지 (ErrorResponse.ts와 같은 형식) */
final class KstTime {

    private static final ZoneId KST = ZoneId.of("Asia/Seoul");

    private KstTime() {
    }

    static String format(Instant instant) {
        return instant.truncatedTo(ChronoUnit.MILLIS).atZone(KST).toOffsetDateTime()
                .format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
    }
}
