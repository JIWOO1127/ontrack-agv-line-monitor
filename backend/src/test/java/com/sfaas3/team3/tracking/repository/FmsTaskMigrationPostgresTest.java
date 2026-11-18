package com.sfaas3.team3.tracking.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.sfaas3.team3.tracking.support.RequiresDocker;
import com.sfaas3.team3.tracking.support.TrackingDb;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.output.MigrateResult;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * V5(FMS task 표, T3-26)가 V1~V4가 이미 반영된 DB(지금의 개발·통합 시험 DB와 같은 상태)에 V5만 더하는지 확인한다.
 * 빈 DB에서 V1~V5 전부는 JdbcTaskRepositoryTest가 본다(TrackingDb.migrate).
 */
@RequiresDocker
class FmsTaskMigrationPostgresTest {

    @Test
    void V1_V4가_반영된_DB에는_V5만_더하고_기존_데이터는_그대로다() {
        try (PostgreSQLContainer pg = TrackingDb.container()) {
            pg.start();
            DataSource ds = new DriverManagerDataSource(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword());
            Flyway.configure().dataSource(ds).target("4").load().migrate();
            JdbcTemplate jdbc = new JdbcTemplate(ds);
            jdbc.update("INSERT INTO work_order (body_no, status, updated_at) VALUES ('PV5-261116-0001', "
                    + "'IN_PROGRESS', now())");

            // 목표를 5로 고정: V6(T3-47)부터는 다른 작업의 마이그레이션이라 이 테스트가 세지 않는다
            MigrateResult result = Flyway.configure().dataSource(ds).target("5").load().migrate();

            assertThat(result.migrationsExecuted).isEqualTo(1);
            assertThat(result.targetSchemaVersion).isEqualTo("5");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM work_order", Integer.class)).isEqualTo(1);
            assertThat(jdbc.queryForList("SELECT table_name FROM information_schema.tables "
                    + "WHERE table_name LIKE 'fms_task%' ORDER BY table_name", String.class))
                    .containsExactly("fms_task", "fms_task_assignment", "fms_task_event");
            // 같은 DB로 앱을 다시 띄워도(재시작) 더 반영할 것이 없다
            assertThat(Flyway.configure().dataSource(ds).target("5").load().migrate().migrationsExecuted).isZero();
        }
    }
}
