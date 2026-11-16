package com.sfaas3.team3.masterdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sfaas3.team3.masterdata.domain.MasterDataRow;
import com.sfaas3.team3.masterdata.domain.MasterDataSet;
import com.sfaas3.team3.masterdata.repository.JdbcMasterDataStore;
import com.sfaas3.team3.masterdata.repository.MasterDataFileReader;
import com.sfaas3.team3.masterdata.repository.MasterDataStore;
import com.sfaas3.team3.masterdata.service.MasterDataCheck;
import com.sfaas3.team3.masterdata.service.MasterDataConflictException;
import com.sfaas3.team3.masterdata.service.MasterDataLoadService;
import com.sfaas3.team3.masterdata.service.MasterDataValidator;
import com.sfaas3.team3.masterdata.support.MasterDataFixture;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.io.FileSystemResource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;

/**
 * 실제 PostgreSQL로 기준정보 적재 변경안(docs/design/master-data-schema.sql) + JdbcMasterDataStore + 트랜잭션을 확인한다.
 *
 * <p>T3_IT_DB_URL 환경 변수가 있을 때만 실행한다(평소 ./gradlew test에서는 건너뜀). UserPostgresIntegrationTest와 같은 방식이다.
 * 일회용 PostgreSQL에만 쓴다. 실행할 때마다 새 schema(it_md_...)를 만들고, 끝나면 지운다.
 * 프로젝트 DB 포트(5433)를 가리키면 실행을 거부한다(AGENTS.md §10).
 *
 * <pre>
 * T3_IT_DB_URL=jdbc:postgresql://localhost:15432/it  T3_IT_DB_USER=it  T3_IT_DB_PASSWORD=...  ./gradlew test --tests '*MasterDataPostgresIntegrationTest'
 * </pre>
 */
@EnabledIfEnvironmentVariable(named = "T3_IT_DB_URL", matches = ".+")
class MasterDataPostgresIntegrationTest {

    static final String SCHEMA = "it_md_" + Long.toString(System.nanoTime(), 36);
    /** 16개 파일의 행 수 합 (MasterDataLoadServiceTest.TOTAL_ROWS와 같음) */
    static final int TOTAL_ROWS = 438;

    static MasterDataSet data;
    static DriverManagerDataSource dataSource;

    static String baseUrl() {
        String url = System.getenv("T3_IT_DB_URL");
        if (url.contains(":5433/")) {
            throw new IllegalStateException("T3_IT_DB_URL이 프로젝트 DB 포트(5433)를 가리킨다. 일회용 PostgreSQL을 쓴다.");
        }
        return url;
    }

    static Connection connect() throws SQLException {
        return DriverManager.getConnection(baseUrl(), System.getenv("T3_IT_DB_USER"), System.getenv("T3_IT_DB_PASSWORD"));
    }

    @BeforeAll
    static void createSchema() throws Exception {
        Path sql = Path.of("../docs/design/master-data-schema.sql");
        if (!Files.exists(sql)) {
            throw new IllegalStateException("스키마 변경안 파일 없음: " + sql.toAbsolutePath());
        }
        try (Connection c = connect(); Statement s = c.createStatement()) {
            s.execute("CREATE SCHEMA " + SCHEMA);
            s.execute("SET search_path TO " + SCHEMA);
            ScriptUtils.executeSqlScript(c, new FileSystemResource(sql));
            ScriptUtils.executeSqlScript(c, new FileSystemResource(sql)); // 두 번 실행해도 된다
        }
        String sep = baseUrl().contains("?") ? "&" : "?";
        dataSource = new DriverManagerDataSource(baseUrl() + sep + "currentSchema=" + SCHEMA,
                System.getenv("T3_IT_DB_USER"), System.getenv("T3_IT_DB_PASSWORD"));

        MasterDataCheck check = new MasterDataValidator(new MasterDataFileReader()).check(MasterDataFixture.REAL_DIR);
        assertThat(check.errors()).isEmpty();
        data = check.data();
    }

    @AfterAll
    static void dropSchema() throws SQLException {
        try (Connection c = connect(); Statement s = c.createStatement()) {
            s.execute("DROP SCHEMA IF EXISTS " + SCHEMA + " CASCADE");
        }
    }

    JdbcTemplate jdbc = new JdbcTemplate(dataSource);

    @BeforeEach
    void emptyTable() {
        jdbc.update("TRUNCATE master_data_row");
    }

    /** 앱 한 번 실행에 해당한다: 스프링 컨텍스트를 새로 띄워 @Transactional 프록시를 거쳐 적재한다. */
    static void startApp(Function<JdbcTemplate, MasterDataStore> storeFactory) {
        try (var ctx = new AnnotationConfigApplicationContext()) {
            ctx.register(TxConfig.class);
            ctx.registerBean(JdbcTemplate.class, () -> new JdbcTemplate(dataSource));
            ctx.registerBean(MasterDataStore.class, () -> storeFactory.apply(ctx.getBean(JdbcTemplate.class)));
            ctx.registerBean(MasterDataLoadService.class);
            ctx.refresh();
            ctx.getBean(MasterDataLoadService.class).load(data);
        }
    }

    static void startApp() {
        startApp(JdbcMasterDataStore::new);
    }

    List<Map<String, Object>> snapshot() {
        return jdbc.queryForList("SELECT id, sheet_file, row_key, row_no, data::text AS data FROM master_data_row ORDER BY id");
    }

    int count() {
        return jdbc.queryForObject("SELECT count(*) FROM master_data_row", Integer.class);
    }

    @Test
    void 첫_실행에_16개_시트의_모든_행이_들어간다() {
        startApp();

        assertThat(count()).isEqualTo(TOTAL_ROWS);
        assertThat(jdbc.queryForObject("SELECT count(DISTINCT sheet_file) FROM master_data_row", Integer.class)).isEqualTo(16);
        assertThat(jdbc.queryForObject(
                "SELECT data->>'node_id' FROM master_data_row WHERE sheet_file = 'stations.json' AND row_key = 'ST-BF-OUT'",
                String.class)).isEqualTo("D_BF");
        assertThat(jdbc.queryForObject(
                "SELECT (data->>'x')::numeric FROM master_data_row WHERE sheet_file = 'stations.json' AND row_key = 'ST-BF-OUT'",
                Double.class)).isEqualTo(112.5);
    }

    @Test
    void 같은_JSON으로_재시작해도_행_수_키_id가_그대로다() {
        startApp();
        List<Map<String, Object>> first = snapshot();

        startApp();
        startApp();

        assertThat(snapshot()).isEqualTo(first);
        assertThat(count()).isEqualTo(TOTAL_ROWS);
    }

    @Test
    void 두_번째_시트를_넣다가_실패하면_첫_시트도_남지_않는다() {
        assertThatThrownBy(() -> startApp(FailOnSecondSheet::new))
                .hasMessageContaining("두 번째 시트에서 실패");

        assertThat(count()).isZero();
    }

    @Test
    void 이미_적재된_DB에서_중간에_실패해도_이전_상태로_돌아간다() {
        startApp();
        List<Map<String, Object>> before = snapshot();
        // 두 시트에서 몇 행을 지워 "넣을 행"이 생기게 한 뒤, 두 번째 시트를 넣다가 실패시킨다
        jdbc.update("DELETE FROM master_data_row WHERE sheet_file IN ('zones.json', 'nodes.json') AND row_no > 10");
        List<Map<String, Object>> partial = snapshot();

        assertThatThrownBy(() -> startApp(FailOnSecondSheet::new)).hasMessageContaining("두 번째 시트에서 실패");

        assertThat(snapshot()).isEqualTo(partial);
        assertThat(partial).hasSizeLessThan(before.size());
    }

    @Test
    void DB_값이_JSON과_다르면_바꾸지_않고_실패한다() {
        startApp();
        jdbc.update("UPDATE master_data_row SET data = jsonb_set(data, '{zone_name}', '\"옛 이름\"') "
                + "WHERE sheet_file = 'zones.json' AND row_key = 'BF'");
        List<Map<String, Object>> before = snapshot();

        assertThatThrownBy(() -> startApp()).isInstanceOf(MasterDataConflictException.class)
                .hasMessageContaining("zones.json").hasMessageContaining("BF");

        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void DB가_같은_키의_두_번째_행을_거부한다() {
        assertThatThrownBy(() -> {
            jdbc.update("INSERT INTO master_data_row (sheet_file, sheet_name, row_key, row_no, data) "
                    + "VALUES ('zones.json', '구역', 'BF', 1, '{}'::jsonb)");
            jdbc.update("INSERT INTO master_data_row (sheet_file, sheet_name, row_key, row_no, data) "
                    + "VALUES ('zones.json', '구역', 'BF', 2, '{}'::jsonb)");
        }).isInstanceOf(DataIntegrityViolationException.class);
    }

    @EnableTransactionManagement(proxyTargetClass = true)
    static class TxConfig {
        @org.springframework.context.annotation.Bean
        PlatformTransactionManager transactionManager() {
            return new DataSourceTransactionManager(dataSource);
        }
    }

    /** 실제 JDBC로 첫 시트는 넣고, 두 번째 시트를 넣을 때 실패한다. */
    static class FailOnSecondSheet extends JdbcMasterDataStore {
        private int calls;

        FailOnSecondSheet(JdbcTemplate jdbc) {
            super(jdbc);
        }

        @Override
        public void insert(String sheetFile, List<MasterDataRow> rows) {
            if (++calls == 2) {
                throw new IllegalStateException("두 번째 시트에서 실패: " + sheetFile);
            }
            super.insert(sheetFile, rows);
        }
    }
}
