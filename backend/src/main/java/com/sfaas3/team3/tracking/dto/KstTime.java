package com.sfaas3.team3.tracking.dto;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;

/** 응답 시각은 +09:00으로 보낸다 (interface.md §1, T3-6 UserListItemResponse와 같음). 저장·계산은 Instant(UTC) */
final class KstTime {

    private static final ZoneId KST = ZoneId.of("Asia/Seoul");

    private KstTime() {
    }

    static OffsetDateTime of(Instant instant) {
        return instant == null ? null : instant.atZone(KST).toOffsetDateTime();
    }
}
