package com.sfaas3.team3.audit.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.sfaas3.team3.audit.domain.AuditLog;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

public record AuditLogResponse(@JsonProperty("actor_id") Long actorId,
        @JsonProperty("occurred_at") String occurredAt, String action, String target, long version) {
    public static AuditLogResponse from(AuditLog log) {
        return new AuditLogResponse(log.actorId(), log.occurredAt().atZone(ZoneId.of("Asia/Seoul"))
                .format(DateTimeFormatter.ISO_OFFSET_DATE_TIME), log.action(), log.target(), log.version());
    }
}
