package com.sfaas3.team3.health.dto;

import com.sfaas3.team3.health.domain.HealthStatus;
import java.time.OffsetDateTime;

/** /api/health 응답 DTO. dbTime은 DB 접속 실패 시 null. */
public record HealthResponse(String status, String db, OffsetDateTime dbTime) {

    public static HealthResponse from(HealthStatus health) {
        return new HealthResponse(health.application().name(), health.database().name(), health.dbTime());
    }
}
