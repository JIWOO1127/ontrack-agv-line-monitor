package com.sfaas3.team3.audit.repository;

import com.sfaas3.team3.audit.domain.AuditLog;
import java.util.List;

public interface AuditLogRepository {
    List<AuditLog> findAll();
}
