package com.sfaas3.team3.audit.repository;

import com.sfaas3.team3.audit.domain.AuditLog;
import java.time.OffsetDateTime;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;

/** 버전 행 자체가 감사 기록이다. 별도 INSERT나 이벤트 구독으로 중복 기록하지 않는다. */
public class JdbcAuditLogRepository implements AuditLogRepository {
    private static final String IMPORTS = """
            SELECT v.applied_by, v.applied_at, v.version,
                   CASE WHEN v.source = 'IMPORT' THEN 'MASTER_DATA_IMPORT' ELSE d.action END AS action,
                   CASE WHEN v.source = 'IMPORT' THEN 'master-data' ELSE d.sheet || '/' || d.row_key END AS target
              FROM master_data_version v
              LEFT JOIN master_data_audit_detail d ON d.version = v.version
             WHERE v.source = 'IMPORT' OR (v.source = 'EDIT' AND d.version IS NOT NULL)
             ORDER BY v.applied_at DESC, v.version DESC
            """;

    private final JdbcTemplate jdbc;

    public JdbcAuditLogRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<AuditLog> findAll() {
        return jdbc.query(IMPORTS, (rs, i) -> new AuditLog(rs.getObject("applied_by", Long.class),
                rs.getObject("applied_at", OffsetDateTime.class).toInstant(),
                rs.getString("action"), rs.getString("target"), rs.getLong("version")));
    }
}
