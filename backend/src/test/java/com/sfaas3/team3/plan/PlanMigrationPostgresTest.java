package com.sfaas3.team3.plan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sfaas3.team3.tracking.support.RequiresDocker;
import com.sfaas3.team3.tracking.support.TrackingDb;
import java.util.List;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.flywaydb.core.api.output.MigrateResult;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Flyway V4(투입 계획 표)가 두 경우 모두 반영되는지 일회용 PostgreSQL 17에서 확인한다.
 * 1) 빈 DB → V1~V4, 2) V1~V3이 이미 반영된 DB(지금의 개발·통합 시험 DB와 같은 상태) → V4만 더한다.
 * 개발 DB·통합 시험 DB에는 붙지 않는다.
 */
@RequiresDocker
class PlanMigrationPostgresTest {

    static final String HASH = "a".repeat(64);
    /** 이 테스트는 V4를 확인한다. V5(T3-26 FMS task) 이후가 생겨도 V4까지만 반영해 같은 것을 본다 */
    static final String V4 = "4";

    @Test
    void 빈_DB에는_V1부터_V4까지_차례로_반영된다() {
        try (PostgreSQLContainer pg = TrackingDb.container()) {
            pg.start();
            DataSource ds = dataSource(pg);

            MigrateResult result = flyway(ds, V4).migrate();

            assertThat(result.migrationsExecuted).isEqualTo(4);
            JdbcTemplate jdbc = new JdbcTemplate(ds);
            assertThat(versions(jdbc)).containsExactly("1", "2", "3", "4");
            assertPlanTablesWork(jdbc);
        }
    }

    @Test
    void V1_V3이_반영된_DB에는_V4만_더하고_기존_데이터는_그대로다() {
        try (PostgreSQLContainer pg = TrackingDb.container()) {
            pg.start();
            DataSource ds = dataSource(pg);
            flyway(ds, "3").migrate();
            JdbcTemplate jdbc = new JdbcTemplate(ds);
            assertThat(versions(jdbc)).containsExactly("1", "2", "3");
            assertThat(tableExists(jdbc, "production_plan")).isFalse();
            jdbc.update("INSERT INTO users (employee_no, password_hash, name, role) "
                    + "VALUES ('00000101', 'x', '관제', 'OPERATOR')");

            MigrateResult result = flyway(ds, V4).migrate();

            assertThat(result.migrationsExecuted).isEqualTo(1);
            assertThat(result.targetSchemaVersion).isEqualTo("4");
            assertThat(versions(jdbc)).containsExactly("1", "2", "3", "4");
            assertThat(jdbc.queryForObject(
                    "SELECT count(*) FROM users WHERE employee_no = '00000101'", Integer.class)).isEqualTo(1);
            assertPlanTablesWork(jdbc);

            // 같은 DB로 앱을 다시 띄워도(재시작) 더 반영할 것이 없다
            assertThat(flyway(ds, V4).migrate().migrationsExecuted).isZero();
        }
    }

    /** 표가 생겼고 승인된 제약(UNIQUE file_hash, UNIQUE (plan_id, seq))이 걸려 있는지 본다 */
    private static void assertPlanTablesWork(JdbcTemplate jdbc) {
        assertThat(tableExists(jdbc, "production_plan")).isTrue();
        assertThat(tableExists(jdbc, "production_plan_item")).isTrue();
        jdbc.update("INSERT INTO production_plan (plan_id, file_hash) VALUES ('PLAN-1', ?)", HASH);
        jdbc.update("INSERT INTO production_plan_item (plan_id, row_no, seq, spec, qty, priority) "
                + "VALUES ('PLAN-1', 2, 1, 'CARGO', 1, 'NORMAL')");
        assertThat(jdbc.queryForObject(
                "SELECT status FROM production_plan WHERE plan_id = 'PLAN-1'", String.class)).isEqualTo("VALIDATED");
        assertThatThrownBy(() -> jdbc.update(
                "INSERT INTO production_plan (plan_id, file_hash) VALUES ('PLAN-2', ?)", HASH))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("INSERT INTO production_plan_item (plan_id, row_no, seq, spec, qty, priority) "
                + "VALUES ('PLAN-1', 3, 1, 'CARGO', 1, 'NORMAL')"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    private static DataSource dataSource(PostgreSQLContainer pg) {
        return new DriverManagerDataSource(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword());
    }

    private static Flyway flyway(DataSource ds, String target) {
        FluentConfiguration config = Flyway.configure().dataSource(ds);
        if (target != null) {
            config.target(target);
        }
        return config.load();
    }

    private static List<String> versions(JdbcTemplate jdbc) {
        return jdbc.queryForList(
                "SELECT version FROM flyway_schema_history WHERE success ORDER BY installed_rank", String.class);
    }

    private static boolean tableExists(JdbcTemplate jdbc, String table) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT to_regclass(?) IS NOT NULL", Boolean.class, table));
    }
}
