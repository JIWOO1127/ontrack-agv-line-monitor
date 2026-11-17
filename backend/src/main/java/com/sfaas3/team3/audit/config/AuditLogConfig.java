package com.sfaas3.team3.audit.config;

import com.sfaas3.team3.audit.repository.AuditLogRepository;
import com.sfaas3.team3.audit.repository.JdbcAuditLogRepository;
import com.sfaas3.team3.masterdata.config.MasterDataProperties;
import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

@Configuration
public class AuditLogConfig {
    @Bean
    AuditLogRepository auditLogRepository(MasterDataProperties properties, JdbcTemplate jdbc) {
        // 메모리 모드의 Excel 반영은 그대로 유지한다. 영속 감사 조회는 DB 모드에서만 지원한다.
        return properties.enabled() && properties.loadToDb() ? new JdbcAuditLogRepository(jdbc) : List::of;
    }
}
