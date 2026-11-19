package com.sfaas3.team3.masterdata;

import static org.assertj.core.api.Assertions.assertThat;

import com.sfaas3.team3.Team3Application;
import com.sfaas3.team3.masterdata.domain.MasterDataSource;
import com.sfaas3.team3.masterdata.domain.MasterDataVersion;
import com.sfaas3.team3.masterdata.repository.MasterDataReader;
import com.sfaas3.team3.masterdata.repository.MasterDataVersionStore;
import com.sfaas3.team3.masterdata.service.MasterDataImportService;
import com.sfaas3.team3.tracking.support.TrackingDb;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * DB 모드 + 빈 공장으로 시작(start-empty=true): 표가 비어도 JSON을 넣지 않고 버전 0 → 적용하면 버전 1 → 재시작해도 버전 1
 * (T3-24 시연 마지막 장면). 일회용 PostgreSQL + 실제 Flyway(V7). JSON 폴더는 없는 경로로 줘서 읽으면 시작이 실패하게 한다.
 */
@Testcontainers
class MasterDataDbModeStartEmptyTest {

    static final String ADMIN_NO = "00000001";

    @Container
    static final PostgreSQLContainer PG = TrackingDb.container();

    static ConfigurableApplicationContext start() {
        Path noJson = Path.of("build", "no-master-data-json-" + System.nanoTime());
        return new SpringApplicationBuilder(Team3Application.class).run(
                "--server.port=0",
                "--spring.datasource.url=" + PG.getJdbcUrl(),
                "--spring.datasource.username=" + PG.getUsername(),
                "--spring.datasource.password=" + PG.getPassword(),
                "--spring.flyway.enabled=true",
                "--ontrack.master-data.load-to-db=true",
                "--ontrack.master-data.start-empty=true",
                "--ontrack.master-data.dir=" + noJson,
                "--BOOTSTRAP_ADMIN_EMPLOYEE_NO=" + ADMIN_NO,
                "--BOOTSTRAP_ADMIN_NAME=관리자",
                "--BOOTSTRAP_ADMIN_PASSWORD=admin-it-1234");
    }

    @Test
    void 빈_DB로_시작해_적용한_버전이_재시작_뒤에도_남는다() {
        try (ConfigurableApplicationContext first = start()) {
            JdbcTemplate jdbc = first.getBean(JdbcTemplate.class);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM master_data_version", Integer.class)).isZero();
            assertThat(first.getBean(MasterDataVersionStore.class).current().version()).isZero();
            assertThat(first.getBean(MasterDataReader.class).findRows("zones.json")).isEmpty();

            long adminId = jdbc.queryForObject("SELECT id FROM users WHERE employee_no = ?", Long.class, ADMIN_NO);
            MasterDataImportService.Applied applied = first.getBean(MasterDataImportService.class)
                    .apply(MasterDataStartEmptyTest.realWorkbook(), 0L, adminId);
            assertThat(applied.version()).isEqualTo(1L);
            assertThat(applied.changed()).isTrue();
        }

        try (ConfigurableApplicationContext second = start()) {
            MasterDataVersion now = second.getBean(MasterDataVersionStore.class).current();
            assertThat(now.version()).isEqualTo(1L);
            assertThat(now.source()).isEqualTo(MasterDataSource.IMPORT);
            assertThat(second.getBean(MasterDataReader.class).findRows("zones.json")).isNotEmpty();
        }
    }
}
