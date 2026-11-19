package com.sfaas3.team3.masterdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;

import com.jayway.jsonpath.JsonPath;
import com.sfaas3.team3.common.realtime.RealtimeChannels;
import com.sfaas3.team3.common.realtime.RealtimePublisher;
import com.sfaas3.team3.masterdata.repository.JdbcMasterDataVersionStore;
import com.sfaas3.team3.masterdata.repository.MasterDataReader;
import com.sfaas3.team3.masterdata.service.MasterDataWorkbookParser;
import com.sfaas3.team3.masterdata.support.MasterDataTestDb;
import com.sfaas3.team3.masterdata.support.XlsxTestFiles;
import com.sfaas3.team3.support.ApiTestSupport;
import com.sfaas3.team3.support.ApiTestSupport.Client;
import com.sfaas3.team3.tracking.support.TrackingDb;
import com.sfaas3.team3.user.domain.Role;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;
import org.springframework.web.context.WebApplicationContext;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * 전체 앱을 DB 기준정보 모드(MASTER_DATA_LOAD_TO_DB=true)로 띄워 같은 API(검증·반영·조회·내보내기)가 DB 최신 버전으로
 * 동작하는지 본다. 일회용 PostgreSQL(Testcontainers) + Flyway V1~V5 + 버전 표 변경안.
 *
 * <p>버전 표 변경안(docs/design/master-data-version-schema.sql)은 사람 리뷰 전이라 main 마이그레이션에 없다.
 * 이 시험에서만 임시 폴더에 V900으로 복사해 Flyway 추가 위치로 실행한다(승인되면 실제 마이그레이션이 이 자리를 대신한다).
 */
@SpringBootTest
@Testcontainers
class MasterDataDbModeApiTest {

    static final String ADMIN_NO = "00000001";
    static final String ADMIN_PASSWORD = "admin-it-1234";
    static final String OPERATOR_NO = "12345678";
    static final String OPERATOR_PASSWORD = "operator-it-1234";

    @Container
    static final PostgreSQLContainer PG = TrackingDb.container();

    static final Path EXTRA_MIGRATIONS = copyVersionSchema();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", PG::getJdbcUrl);
        registry.add("spring.datasource.username", PG::getUsername);
        registry.add("spring.datasource.password", PG::getPassword);
        registry.add("spring.flyway.enabled", () -> "true");
        registry.add("spring.flyway.locations",
                () -> "classpath:db/migration,filesystem:" + EXTRA_MIGRATIONS.toAbsolutePath());
        registry.add("ontrack.master-data.load-to-db", () -> "true");
        registry.add("BOOTSTRAP_ADMIN_EMPLOYEE_NO", () -> ADMIN_NO);
        registry.add("BOOTSTRAP_ADMIN_NAME", () -> "관리자");
        registry.add("BOOTSTRAP_ADMIN_PASSWORD", () -> ADMIN_PASSWORD);
    }

    static Path copyVersionSchema() {
        try {
            Path dir = Files.createTempDirectory("t3-master-data-version");
            Files.copy(MasterDataTestDb.VERSION_SCHEMA, dir.resolve("V900__master_data_version_proposal.sql"));
            Files.copy(MasterDataTestDb.AUDIT_SCHEMA, dir.resolve("V901__master_data_audit_proposal.sql"));
            dir.toFile().deleteOnExit();
            return dir;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Autowired
    WebApplicationContext context;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    MasterDataReader reader;

    @Autowired
    PasswordEncoder passwordEncoder;

    @MockitoBean
    RealtimePublisher realtime;

    static MockMultipartHttpServletRequestBuilder upload(byte[] file) {
        return multipart("/api/master-data/imports").file(new MockMultipartFile("file", "master.xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", file));
    }

    static String body(MockHttpServletResponse res) throws Exception {
        return res.getContentAsString(StandardCharsets.UTF_8);
    }

    @Test
    void DB_모드에서_검증_반영_조회_내보내기가_같은_최신_버전을_쓴다() throws Exception {
        assertThat(reader).isInstanceOf(JdbcMasterDataVersionStore.class);
        assertThat(jdbc.queryForList("SELECT version FROM master_data_version", Long.class)).containsExactly(1L);
        MockMvc mvc = ApiTestSupport.mockMvc(context);
        Client admin = new Client(mvc);
        assertThat(admin.login(ADMIN_NO, ADMIN_PASSWORD).getResponse().getStatus()).isEqualTo(200);
        byte[] exported = admin.perform(get("/api/master-data/export")).getResponse().getContentAsByteArray();
        byte[] changed = XlsxTestFiles.editSheet(exported, "agvs.json", XlsxTestFiles.setText("K2", "DB 모드 반영"));

        jdbc.update("INSERT INTO users (employee_no, password_hash, name, role) VALUES (?, ?, ?, ?) "
                        + "ON CONFLICT (employee_no) DO NOTHING",
                OPERATOR_NO, passwordEncoder.encode(OPERATOR_PASSWORD), "관제 요원", Role.OPERATOR.name());

        // 감사 조회는 ADMIN 전용이다. GET이라 CSRF 없이도 인증·권한 결과를 확인할 수 있다.
        Client anonymous = new Client(mvc);
        anonymous.fetchCsrf();
        assertThat(anonymous.perform(get("/api/audit-logs")).getResponse().getStatus()).isEqualTo(401);
        Client operator = new Client(mvc);
        assertThat(operator.login(OPERATOR_NO, OPERATOR_PASSWORD).getResponse().getStatus()).isEqualTo(200);
        assertThat(operator.perform(get("/api/audit-logs")).getResponse().getStatus()).isEqualTo(403);

        // FILE 시작 적재, dry-run, changed:false, 검증 실패, 409 충돌은 성공한 변경 이력에 포함하지 않는다.
        MockHttpServletResponse initialAudit = admin.perform(get("/api/audit-logs")).getResponse();
        assertThat(initialAudit.getStatus()).as(body(initialAudit)).isEqualTo(200);
        assertThat(JsonPath.<List<Object>>read(body(initialAudit), "$.items")).isEmpty();
        assertThat(JsonPath.<Integer>read(body(initialAudit), "$.total")).isZero();

        MockHttpServletResponse preview = admin.perform(upload(changed).param("dry_run", "true")).getResponse();
        assertThat(preview.getStatus()).isEqualTo(200);
        assertThat(JsonPath.<Boolean>read(body(preview), "$.ok")).isTrue();
        assertThat(JsonPath.<Integer>read(body(preview), "$.current_version")).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM master_data_version", Integer.class)).isEqualTo(1);
        verify(realtime, never()).publish(eq(RealtimeChannels.MASTER_DATA), any());

        MockHttpServletResponse unchanged = admin.perform(upload(exported).header("If-Match", "1")).getResponse();
        assertThat(unchanged.getStatus()).as(body(unchanged)).isEqualTo(200);
        assertThat(JsonPath.<Boolean>read(body(unchanged), "$.changed")).isFalse();

        byte[] invalid = XlsxTestFiles.editSheet(exported, "agvs.json", XlsxTestFiles.setText("D2", "ST-WAIT-X"));
        assertThat(admin.perform(upload(invalid).header("If-Match", "1")).getResponse().getStatus()).isEqualTo(400);
        assertThat(admin.perform(upload(changed).header("If-Match", "99")).getResponse().getStatus()).isEqualTo(409);
        assertThat(JsonPath.<Integer>read(body(admin.perform(get("/api/audit-logs")).getResponse()), "$.total"))
                .isZero();

        MockHttpServletResponse applied = admin.perform(upload(changed).header("If-Match", "1")).getResponse();
        assertThat(applied.getStatus()).as(body(applied)).isEqualTo(200);
        assertThat(JsonPath.<Map<String, Object>>read(body(applied), "$"))
                .containsEntry("version", 2).containsEntry("changed", true);

        Map<String, Object> row = jdbc.queryForMap(
                "SELECT v.source, v.applied_by AS id, u.employee_no FROM master_data_version v "
                        + "JOIN users u ON u.id = v.applied_by WHERE v.version = 2");
        assertThat(row).containsEntry("source", "IMPORT").containsEntry("employee_no", ADMIN_NO);

        MockHttpServletResponse audit = admin.perform(get("/api/audit-logs")).getResponse();
        assertThat(audit.getStatus()).as(body(audit)).isEqualTo(200);
        Map<String, Object> auditBody = JsonPath.read(body(audit), "$");
        assertThat(auditBody).containsOnlyKeys("items", "total").containsEntry("total", 1);
        List<Map<String, Object>> auditItems = JsonPath.read(body(audit), "$.items");
        assertThat(auditItems).singleElement().satisfies(item -> {
            assertThat(item).containsOnlyKeys("actor_id", "occurred_at", "action", "target", "version")
                    .containsEntry("actor_id", ((Number) row.get("id")).intValue())
                    .containsEntry("action", "MASTER_DATA_IMPORT")
                    .containsEntry("target", "master-data")
                    .containsEntry("version", 2);
            assertThat((String) item.get("occurred_at"))
                    .matches("\\d{4}-\\d\\d-\\d\\dT[0-9:.]+\\+09:00");
        });
        assertThat(body(audit)).doesNotContain(ADMIN_PASSWORD, OPERATOR_PASSWORD, "DB 모드 반영", "file_sha256",
                "token");
        assertThat(JsonPath.<String>read(body(admin.perform(get("/api/master-data/agvs")).getResponse()),
                "$.rows[0].comm")).isEqualTo("DB 모드 반영");
        byte[] after = admin.perform(get("/api/master-data/export")).getResponse().getContentAsByteArray();
        assertThat(new MasterDataWorkbookParser().parse(after).data().rows("agvs.json").getFirst())
                .containsEntry("comm", "DB 모드 반영");
        verify(realtime, times(1)).publish(eq(RealtimeChannels.MASTER_DATA), any());

        // 같은 요청 다시: 409, 버전 그대로
        MockHttpServletResponse again = admin.perform(upload(changed).header("If-Match", "1")).getResponse();
        assertThat(again.getStatus()).isEqualTo(409);
        assertThat(jdbc.queryForList("SELECT version FROM master_data_version ORDER BY version", Long.class))
                .containsExactly(1L, 2L);
        assertThat(JsonPath.<Integer>read(body(admin.perform(get("/api/audit-logs")).getResponse()), "$.total"))
                .isEqualTo(1);

        MockHttpServletResponse deleted = admin.perform(delete("/api/master-data/equipment/rows/IN-EQ1")
                .header("If-Match", "2")).getResponse();
        assertThat(deleted.getStatus()).as(body(deleted)).isEqualTo(200);
        MockHttpServletResponse afterDelete = admin.perform(get("/api/audit-logs")).getResponse();
        assertThat(JsonPath.<Integer>read(body(afterDelete), "$.total")).isEqualTo(2);
        assertThat(JsonPath.<List<String>>read(body(afterDelete), "$.items[*].action"))
                .containsExactly("MASTER_DATA_ROW_DELETE", "MASTER_DATA_IMPORT");
        assertThat(JsonPath.<List<String>>read(body(afterDelete), "$.items[*].target"))
                .containsExactly("equipment/IN-EQ1", "master-data");
        assertThat(JsonPath.<List<Integer>>read(body(afterDelete), "$.items[*].version"))
                .containsExactly(3, 2);
    }
}
