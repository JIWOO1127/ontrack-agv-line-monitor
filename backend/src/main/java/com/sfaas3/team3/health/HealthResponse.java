package com.sfaas3.team3.health;

import java.time.OffsetDateTime;

/** /api/health 응답 DTO. dbTime은 DB 접속 실패 시 null. */
public record HealthResponse(String status, String db, OffsetDateTime dbTime) {
}
