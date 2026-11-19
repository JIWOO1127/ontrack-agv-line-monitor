package com.sfaas3.team3.masterdata;

import static org.assertj.core.api.Assertions.assertThat;

import com.sfaas3.team3.Team3Application;
import com.sfaas3.team3.masterdata.domain.MasterDataSet;
import com.sfaas3.team3.masterdata.domain.MasterDataSource;
import com.sfaas3.team3.masterdata.domain.MasterDataVersion;
import com.sfaas3.team3.masterdata.repository.JdbcMasterDataVersionStore;
import com.sfaas3.team3.masterdata.repository.MasterDataReader;
import com.sfaas3.team3.masterdata.repository.MasterDataVersionStore;
import com.sfaas3.team3.masterdata.service.MasterDataExportService;
import com.sfaas3.team3.masterdata.service.MasterDataImportService;
import com.sfaas3.team3.masterdata.support.XlsxTestFiles;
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
 * DB 기준정보 모드(load-to-db=true)에서 Excel 반영이 서버를 다시 켠 뒤에도 남는지 본다(T3-24 시연 마지막 장면).
 *
 * <p>일회용 PostgreSQL(Testcontainers) + 실제 Flyway(classpath:db/migration만). 버전 표를 시험에서 따로 만들지 않으므로
 * V7(master_data_version, master_data_audit_detail)이 없으면 첫 시작부터 실패한다.
 * 같은 DB로 앱을 두 번 띄운다. 두 번째는 JSON 폴더를 없는 경로로 줘서, JSON을 읽으면 시작이 실패하게 한다.
 */
@Testcontainers
class MasterDataDbModeRestartTest {

    static final String ADMIN_NO = "00000001";

    @Container
    static final PostgreSQLContainer PG = TrackingDb.container();

    static ConfigurableApplicationContext start(String masterDataDir) {
        return new SpringApplicationBuilder(Team3Application.class).run(
                "--server.port=0",
                "--spring.datasource.url=" + PG.getJdbcUrl(),
                "--spring.datasource.username=" + PG.getUsername(),
                "--spring.datasource.password=" + PG.getPassword(),
                "--spring.flyway.enabled=true",
                "--ontrack.master-data.load-to-db=true",
                "--ontrack.master-data.dir=" + masterDataDir,
                "--BOOTSTRAP_ADMIN_EMPLOYEE_NO=" + ADMIN_NO,
                "--BOOTSTRAP_ADMIN_NAME=관리자",
                "--BOOTSTRAP_ADMIN_PASSWORD=admin-it-1234");
    }

    @Test
    void Excel_반영한_버전이_재시작_뒤에도_남고_JSON_폴더를_읽지_않는다() {
        MasterDataSet appliedData;
        try (ConfigurableApplicationContext first = start("../docs/design/master-data")) {
            MasterDataVersionStore store = first.getBean(MasterDataVersionStore.class);
            assertThat(store.current().version()).isEqualTo(1L);
            assertThat(store.current().source()).isEqualTo(MasterDataSource.FILE);

            byte[] exported = first.getBean(MasterDataExportService.class).export();
            byte[] changed = XlsxTestFiles.editSheet(exported, "agvs.json",
                    XlsxTestFiles.setText("K2", "재시작 뒤에도 남음"));
            long adminId = first.getBean(JdbcTemplate.class)
                    .queryForObject("SELECT id FROM users WHERE employee_no = ?", Long.class, ADMIN_NO);

            MasterDataImportService.Applied applied =
                    first.getBean(MasterDataImportService.class).apply(changed, 1L, adminId);
            assertThat(applied.version()).isEqualTo(2L);
            assertThat(applied.changed()).isTrue();
            appliedData = store.current().data();
        }

        Path noJson = Path.of("build", "no-master-data-json-" + System.nanoTime());
        try (ConfigurableApplicationContext second = start(noJson.toString())) {
            assertThat(second.getBean(MasterDataReader.class)).isInstanceOf(JdbcMasterDataVersionStore.class);
            MasterDataVersion now = second.getBean(MasterDataVersionStore.class).current();
            assertThat(now.version()).isEqualTo(2L);
            assertThat(now.source()).isEqualTo(MasterDataSource.IMPORT);
            assertThat(now.data().sameRowsAs(appliedData)).isTrue();
            assertThat(second.getBean(MasterDataReader.class).findRows("agvs.json").getFirst())
                    .containsEntry("comm", "재시작 뒤에도 남음");
            assertThat(second.getBean(JdbcTemplate.class)
                    .queryForList("SELECT version FROM master_data_version ORDER BY version", Long.class))
                    .containsExactly(1L, 2L);
        }
    }
}
