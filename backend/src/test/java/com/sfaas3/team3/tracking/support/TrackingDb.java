package com.sfaas3.team3.tracking.support;

import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Testcontainers PostgreSQL에 실제 마이그레이션(db/migration)만 반영하고 JdbcTemplate을 만든다.
 * 운영 DB와 같은 스키마로 시험하기 위해 마이그레이션 밖의 SQL은 적용하지 않는다 (T3-79).
 */
public final class TrackingDb {

    /** compose.yml과 같은 이미지 태그 (AGENTS.md §2) */
    public static final String POSTGRES_IMAGE = "postgres:17";

    private TrackingDb() {
    }

    public static PostgreSQLContainer container() {
        return new PostgreSQLContainer(POSTGRES_IMAGE);
    }

    public static JdbcTemplate migrate(PostgreSQLContainer pg) {
        DataSource dataSource = new DriverManagerDataSource(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword());
        Flyway.configure().dataSource(dataSource).load().migrate();
        return new JdbcTemplate(dataSource);
    }

    /** 테스트끼리 섞이지 않게 M8 표를 비운다. users(V1)는 건드리지 않는다. */
    public static void clear(JdbcTemplate jdbc) {
        jdbc.execute("TRUNCATE work_order_event, work_order_step, work_order, equipment_event, equipment_state, "
                + "line_state, agv_state, fms_task, fms_task_event, fms_task_assignment, equip_event_message "
                + "RESTART IDENTITY");
    }

    public static int count(JdbcTemplate jdbc, String table) {
        return jdbc.queryForObject("SELECT count(*) FROM " + table, Integer.class); // 표 이름은 테스트 상수만 넣는다
    }
}
