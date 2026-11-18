package com.sfaas3.team3.audit.controller;

import com.sfaas3.team3.audit.dto.AuditLogListResponse;
import com.sfaas3.team3.audit.service.AuditLogService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class AuditLogController {
    private final AuditLogService service;

    public AuditLogController(AuditLogService service) {
        this.service = service;
    }

    @GetMapping("/api/audit-logs")
    public AuditLogListResponse list() {
        return AuditLogListResponse.from(service.list());
    }
}
