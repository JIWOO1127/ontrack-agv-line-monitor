package com.sfaas3.team3.audit.service;

import com.sfaas3.team3.audit.domain.AuditLog;
import com.sfaas3.team3.audit.repository.AuditLogRepository;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AuditLogService {
    private final AuditLogRepository repository;

    public AuditLogService(AuditLogRepository repository) {
        this.repository = repository;
    }

    @Transactional(readOnly = true)
    public List<AuditLog> list() {
        return repository.findAll();
    }
}
