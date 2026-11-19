package com.sfaas3.team3.masterdata.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.sfaas3.team3.masterdata.domain.MasterDataChange;
import com.sfaas3.team3.masterdata.domain.MasterDataSet;
import com.sfaas3.team3.masterdata.domain.MasterDataSource;
import com.sfaas3.team3.masterdata.support.MasterDataFixture;
import com.sfaas3.team3.masterdata.support.MasterDataTestDb;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.transaction.support.TransactionTemplate;

/** 행 편집 버전과 감사 상세가 같은 PostgreSQL 트랜잭션에 남는지 확인한다. */
@EnabledIfEnvironmentVariable(named = "T3_IT_DB_URL", matches = ".+")
class JdbcRowAuditPostgresIntegrationTest {

    static MasterDataTestDb db;
    static JdbcTemplate jdbc;
    static TransactionTemplate tx;
    static MasterDataSet real;

    @BeforeAll
    static void createSchema() throws Exception {
        db = MasterDataTestDb.create("it_ma");
        jdbc = new JdbcTemplate(db.dataSource());
        tx = new TransactionTemplate(new DataSourceTransactionManager(db.dataSource()));
        try (var connection = db.dataSource().getConnection()) {
            ScriptUtils.executeSqlScript(connection,
                    new FileSystemResource("../docs/design/master-data-audit-schema.sql"));
        }
        real = new MasterDataFileReader().read(MasterDataFixture.REAL_DIR).data();
    }

    @AfterAll
    static void dropSchema() throws Exception {
        db.close();
    }

    @BeforeEach
    void reset() {
        jdbc.execute("TRUNCATE master_data_audit_detail, master_data_version");
    }

    @Test
    void 행_삭제_버전과_감사_상세를_함께_커밋한다() {
        JdbcMasterDataVersionStore store = new JdbcMasterDataVersionStore(jdbc);
        store.initialize(real, Instant.parse("2026-11-17T00:00:00Z"));
        var rows = new ArrayList<>(real.rows("equipment.json"));
        rows.removeFirst();

        tx.executeWithoutResult(status -> store.apply(new MasterDataChange(1,
                real.withRows("equipment.json", rows), Instant.parse("2026-11-17T01:00:00Z"),
                MasterDataSource.EDIT, null, null,
                new MasterDataChange.RowAudit("MASTER_DATA_ROW_DELETE", "equipment", "S2-EQ1"))));

        assertThat(jdbc.queryForList("SELECT version, action, sheet, row_key FROM master_data_audit_detail"))
                .containsExactly(Map.of("version", 2L, "action", "MASTER_DATA_ROW_DELETE",
                        "sheet", "equipment", "row_key", "S2-EQ1"));
    }

    @Test
    void 트랜잭션이_롤백되면_버전과_감사_상세가_모두_남지_않는다() {
        JdbcMasterDataVersionStore store = new JdbcMasterDataVersionStore(jdbc);
        store.initialize(real, Instant.parse("2026-11-17T00:00:00Z"));
        var rows = new ArrayList<>(real.rows("agvs.json"));
        rows.removeFirst();

        tx.executeWithoutResult(status -> {
            store.apply(new MasterDataChange(1, real.withRows("agvs.json", rows),
                    Instant.parse("2026-11-17T01:00:00Z"), MasterDataSource.EDIT, null, null,
                    new MasterDataChange.RowAudit("MASTER_DATA_ROW_DELETE", "agvs", "AGV-B01")));
            status.setRollbackOnly();
        });

        assertThat(jdbc.queryForList("SELECT version FROM master_data_version", Long.class)).containsExactly(1L);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM master_data_audit_detail", Integer.class)).isZero();
    }
}
