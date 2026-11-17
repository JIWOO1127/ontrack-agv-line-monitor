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
 * V6(설비 이벤트 표, T3-47)이 V1~V5가 이미 반영된 DB(지금의 개발·통합 시험 DB와 같은 상태)에 V6만 더하는지 확인한다.
 * 빈 DB에서 V1~V6 전부는 JdbcEquipEventRepositoryTest가 본다(TrackingDb.migrate).
 */
@RequiresDocker
class EquipEventMigrationPostgresTest {

    @Test
    void V1_V5가_반영된_DB에는_V6만_더하고_기존_데이터는_그대로다() {
        try (PostgreSQLContainer pg = TrackingDb.container()) {
            pg.start();
            DataSource ds = new DriverManagerDataSource(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword());
            Flyway.configure().dataSource(ds).target("5").load().migrate();
            JdbcTemplate jdbc = new JdbcTemplate(ds);
            jdbc.update("INSERT INTO work_order (body_no, status, updated_at) VALUES ('PV5-261116-0001', "
                    + "'IN_PROGRESS', now())");

            // 목표를 6으로 고정: V7부터는 다른 작업의 마이그레이션이라 이 테스트가 세지 않는다
            MigrateResult result = Flyway.configure().dataSource(ds).target("6").load().migrate();

            assertThat(result.migrationsExecuted).isEqualTo(1);
            assertThat(result.targetSchemaVersion).isEqualTo("6");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM work_order", Integer.class)).isEqualTo(1);
            assertThat(jdbc.queryForList("SELECT table_name FROM information_schema.tables "
                    + "WHERE table_name = 'equip_event_message'", String.class))
                    .containsExactly("equip_event_message");
            // 같은 DB로 앱을 다시 띄워도(재시작) 더 반영할 것이 없다
            assertThat(Flyway.configure().dataSource(ds).target("6").load().migrate().migrationsExecuted).isZero();
        }
    }
}
