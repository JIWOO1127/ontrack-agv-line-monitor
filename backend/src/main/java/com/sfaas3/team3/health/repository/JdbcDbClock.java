package com.sfaas3.team3.health.repository;

import java.time.OffsetDateTime;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class JdbcDbClock implements DbClock {

    private final JdbcTemplate jdbcTemplate;

    public JdbcDbClock(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public OffsetDateTime now() {
        // 파라미터가 없는 고정 SQL. DB가 응답하는지만 확인한다.
        return jdbcTemplate.queryForObject("SELECT now()", OffsetDateTime.class);
    }
}
