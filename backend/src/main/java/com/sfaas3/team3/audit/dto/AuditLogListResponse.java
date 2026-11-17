package com.sfaas3.team3.audit.dto;

import com.sfaas3.team3.audit.domain.AuditLog;
import java.util.List;

public record AuditLogListResponse(List<AuditLogResponse> items, long total) {
    public static AuditLogListResponse from(List<AuditLog> logs) {
        return new AuditLogListResponse(logs.stream().map(AuditLogResponse::from).toList(), logs.size());
    }
}
