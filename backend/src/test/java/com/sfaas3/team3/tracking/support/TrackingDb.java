package com.sfaas3.team3.tracking.support;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Testcontainers PostgreSQL에 실제 마이그레이션(db/migration)을 반영하고 JdbcTemplate을 만든다.
 * 현재는 T3-71 검토용 SQL도 이어서 적용한다. DB 테스트 성공은 이 후보 스키마 기준이며,
 * 운영 Flyway만 적용한 DB에 T3-71 코드를 배포할 수 있다는 뜻은 아니다.
 */
public final class TrackingDb {

    /** compose.yml과 같은 이미지 태그 (AGENTS.md §2) */
    public static final String POSTGRES_IMAGE = "postgres:17";
    /** AGENTS.md §10에 따라 운영 migration 반영 전, disposable DB에만 적용하는 T3-71 검토안. */
    private static final Path KIT_SUPPLY_PROPOSAL =
            Path.of("..", "docs", "plan", "T3-71-V8__add_fms_task_kit_supply.sql");

    private TrackingDb() {
    }

    public static PostgreSQLContainer container() {
        return new PostgreSQLContainer(POSTGRES_IMAGE);
    }

    public static JdbcTemplate migrate(PostgreSQLContainer pg) {
        DataSource dataSource = new DriverManagerDataSource(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword());
        Flyway.configure().dataSource(dataSource).load().migrate();
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        applyKitSupplyProposal(jdbc);
        return jdbc;
    }

    /** 운영 migration에는 넣지 않은 리뷰용 SQL을 테스트 컨테이너에만 적용한다. */
    public static void applyKitSupplyProposal(JdbcTemplate jdbc) {
        try {
            jdbc.execute(Files.readString(KIT_SUPPLY_PROPOSAL));
        } catch (IOException e) {
            throw new UncheckedIOException("T3-71 DB 변경안을 읽을 수 없다: " + KIT_SUPPLY_PROPOSAL, e);
        }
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
