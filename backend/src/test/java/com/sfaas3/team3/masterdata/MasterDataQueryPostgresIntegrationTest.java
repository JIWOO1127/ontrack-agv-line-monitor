package com.sfaas3.team3.masterdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import com.jayway.jsonpath.JsonPath;
import com.sfaas3.team3.common.exception.GlobalExceptionHandler;
import com.sfaas3.team3.masterdata.controller.MasterDataController;
import com.sfaas3.team3.masterdata.domain.MasterDataSet;
import com.sfaas3.team3.masterdata.repository.JdbcMasterDataStore;
import com.sfaas3.team3.masterdata.repository.MasterDataFileReader;
import com.sfaas3.team3.masterdata.repository.MasterDataStore;
import com.sfaas3.team3.masterdata.service.MasterDataCheck;
import com.sfaas3.team3.masterdata.service.MasterDataLoadService;
import com.sfaas3.team3.masterdata.service.MasterDataQueryService;
import com.sfaas3.team3.masterdata.service.MasterDataTrackingProvider;
import com.sfaas3.team3.masterdata.service.MasterDataValidator;
import com.sfaas3.team3.masterdata.support.FakeMasterDataReader;
import com.sfaas3.team3.masterdata.support.MasterDataFixture;
import com.sfaas3.team3.tracking.domain.MasterData;
import com.sfaas3.team3.tracking.support.TestMasterData;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import tools.jackson.databind.node.ObjectNode;

/**
 * 같은 적재 데이터(master_data_row, 변경안 docs/design/master-data-schema.sql)가 REST와 M8 조회에 모두 반영되는지
 * 실제 PostgreSQL로 확인한다. 둘 다 MasterDataQueryService → JdbcMasterDataStore(MasterDataReader)로 읽는다.
 *
 * <p>T3_IT_DB_URL 환경 변수가 있을 때만 실행한다(일회용 PostgreSQL만, 프로젝트 DB 포트 5433 거부).
 * 실행할 때마다 새 schema(it_mq_...)를 만들고 끝나면 지운다. 권한·로그인은 MasterDataApiTest가 본다(여기서는 컨트롤러만).
 */
@EnabledIfEnvironmentVariable(named = "T3_IT_DB_URL", matches = ".+")
class MasterDataQueryPostgresIntegrationTest {

    static final String SCHEMA = "it_mq_" + Long.toString(System.nanoTime(), 36);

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
        }
        String sep = baseUrl().contains("?") ? "&" : "?";
        dataSource = new DriverManagerDataSource(baseUrl() + sep + "currentSchema=" + SCHEMA,
                System.getenv("T3_IT_DB_USER"), System.getenv("T3_IT_DB_PASSWORD"));
    }

    @AfterAll
    static void dropSchema() throws SQLException {
        try (Connection c = connect(); Statement s = c.createStatement()) {
            s.execute("DROP SCHEMA IF EXISTS " + SCHEMA + " CASCADE");
        }
    }

    JdbcTemplate jdbc = new JdbcTemplate(dataSource);
    MasterDataQueryService service = new MasterDataQueryService(new JdbcMasterDataStore(jdbc));
    MockMvc mvc = MockMvcBuilders.standaloneSetup(new MasterDataController(service))
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();

    @BeforeEach
    void emptyTable() {
        jdbc.update("TRUNCATE master_data_row");
    }

    @EnableTransactionManagement
    static class TxConfig {
        @Bean
        PlatformTransactionManager transactionManager() {
            return new DataSourceTransactionManager(dataSource);
        }
    }

    /** 앱 시작 때 적재와 같다: 검사 → @Transactional 프록시를 거쳐 master_data_row에 넣는다. */
    static void load(Path dir) {
        MasterDataCheck check = new MasterDataValidator(new MasterDataFileReader()).check(dir);
        assertThat(check.errors()).isEmpty();
        MasterDataSet data = check.data();
        try (var ctx = new AnnotationConfigApplicationContext()) {
            ctx.register(TxConfig.class);
            ctx.registerBean(JdbcTemplate.class, () -> new JdbcTemplate(dataSource));
            ctx.registerBean(MasterDataStore.class, () -> new JdbcMasterDataStore(ctx.getBean(JdbcTemplate.class)));
            ctx.registerBean(MasterDataLoadService.class);
            ctx.refresh();
            ctx.getBean(MasterDataLoadService.class).load(data);
        }
    }

    String getSheet(String sheet) throws Exception {
        MockHttpServletResponse res = mvc.perform(get("/api/master-data/" + sheet)).andReturn().getResponse();
        assertThat(res.getStatus()).as(sheet).isEqualTo(200);
        return res.getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
    }

    MasterData m8() {
        return new MasterDataTrackingProvider(service).load();
    }

    @Test
    void 적재_전_빈_표에서는_REST가_빈_rows이고_M8은_분명한_오류다() throws Exception {
        assertThat(JsonPath.<List<Object>>read(getSheet("nodes"), "$.rows")).isEmpty();
        org.assertj.core.api.Assertions.assertThatThrownBy(this::m8)
                .hasMessageContaining("기준정보가 적재되지 않았다");
    }

    @Test
    void 저장소_JSON을_적재하면_REST는_시트_순서와_값이_원본과_같고_M8은_손으로_적은_값과_같다() throws Exception {
        load(MasterDataFixture.REAL_DIR);
        FakeMasterDataReader original = FakeMasterDataReader.real();

        for (String sheet : MasterDataQueryService.API_SHEETS) {
            List<Map<String, Object>> rows = JsonPath.read(getSheet(sheet), "$.rows");
            assertThat(rows).as(sheet).isEqualTo(original.findRows(sheet + ".json"));
        }
        assertThat(m8()).isEqualTo(TestMasterData.basic());
    }

    @Test
    void 바뀐_기준정보를_적재하면_REST와_M8에_같이_반영된다(@TempDir Path tmp) throws Exception {
        MasterDataFixture fixture = MasterDataFixture.copyOfReal(tmp);
        fixture.edit("agvs.json", body -> {
            ObjectNode copy = ((ObjectNode) body.get("rows").get(0)).deepCopy();
            copy.put("agv_id", "AGV-B05");
            ((tools.jackson.databind.node.ArrayNode) body.get("rows")).add(copy);
        });
        int commLostRow = 0;
        var settings = new MasterDataFileReader().read(tmp).data().rows("settings.json");
        for (int i = 0; i < settings.size(); i++) {
            if ("통신 끊김 판정 시간".equals(settings.get(i).get("item"))) {
                commLostRow = i;
            }
        }
        fixture.editRow("settings.json", commLostRow, row -> row.put("value", 7));
        load(tmp);

        List<String> agvIds = JsonPath.read(getSheet("agvs"), "$.rows[*].agv_id");
        assertThat(agvIds).containsExactly("AGV-B01", "AGV-B02", "AGV-B03", "AGV-B04", "AGV-P01", "AGV-P02", "AGV-B05");
        MasterData m8 = m8();
        assertThat(m8.agvIds()).containsExactlyInAnyOrderElementsOf(agvIds);
        assertThat(m8.commLostAfter()).isEqualTo(Duration.ofSeconds(7));
    }
}
