package com.sfaas3.team3.masterdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;

import com.jayway.jsonpath.JsonPath;
import com.sfaas3.team3.common.realtime.RealtimeChannels;
import com.sfaas3.team3.common.realtime.RealtimePublisher;
import com.sfaas3.team3.masterdata.dto.MasterDataChangedMessage;
import com.sfaas3.team3.masterdata.support.XlsxTestFiles;
import com.sfaas3.team3.support.ApiTestSupport;
import com.sfaas3.team3.support.ApiTestSupport.Client;
import com.sfaas3.team3.support.FakeUserRepositoryConfig;
import com.sfaas3.team3.user.domain.Role;
import com.sfaas3.team3.user.repository.InMemoryUserRepository;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;
import org.springframework.web.context.WebApplicationContext;

/**
 * POST /api/master-data/imports (C04, docs/api/master-data-admin.md 3.5). ADMIN만, 세션 + CSRF.
 * 반영하면 메모리 기준정보가 바뀌므로 다른 시험과 컨텍스트를 나누지 않는다(@DirtiesContext).
 * 시험마다 버전을 검증 응답에서 읽는다(시험 순서에 기대지 않는다).
 */
@SpringBootTest
@Import(FakeUserRepositoryConfig.class)
@DirtiesContext
class MasterDataImportApiTest {

    static final String ADMIN_NO = "00000001";
    static final String OPERATOR_NO = "12345678";
    /** AGV 시트 2행(AGV-B01)의 comm·home_station 칸 */
    static final String COMM = "K2";
    static final String HOME_STATION = "D2";
    static final String XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";

    @Autowired
    WebApplicationContext context;

    @Autowired
    InMemoryUserRepository repository;

    @Autowired
    PasswordEncoder passwordEncoder;

    @MockitoBean
    RealtimePublisher realtime;

    MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = ApiTestSupport.mockMvc(context);
        repository.clear();
        repository.seed(ADMIN_NO, passwordEncoder.encode("admin1234"), "관리자", Role.ADMIN, true);
        repository.seed(OPERATOR_NO, passwordEncoder.encode("user1234"), "홍길동", Role.OPERATOR, true);
        clearInvocations(realtime);
    }

    Client admin() throws Exception {
        return loggedIn(ADMIN_NO, "admin1234");
    }

    Client loggedIn(String employeeNo, String password) throws Exception {
        Client client = new Client(mvc);
        assertThat(client.login(employeeNo, password).getResponse().getStatus()).isEqualTo(200);
        return client;
    }

    static MockMultipartHttpServletRequestBuilder dryRun(byte[] file) {
        return upload(file).param("dry_run", "true");
    }

    static MockMultipartHttpServletRequestBuilder upload(byte[] file) {
        return multipart("/api/master-data/imports").file(new MockMultipartFile("file", "master.xlsx", XLSX, file));
    }

    byte[] export(Client admin) throws Exception {
        return admin.perform(get("/api/master-data/export")).getResponse().getContentAsByteArray();
    }

    static String body(MockHttpServletResponse res) throws Exception {
        return res.getContentAsString(StandardCharsets.UTF_8);
    }

    static void assertError(MockHttpServletResponse res, int status, String code) throws Exception {
        assertThat(res.getStatus()).as(body(res)).isEqualTo(status);
        assertThat(res.getContentType()).startsWith("application/json");
        assertThat(JsonPath.<Map<String, Object>>read(body(res), "$"))
                .containsOnlyKeys("status", "code", "message", "errors", "ts");
        assertThat(JsonPath.<String>read(body(res), "$.code")).isEqualTo(code);
    }

    long currentVersion(Client admin, byte[] file) throws Exception {
        return JsonPath.<Number>read(body(admin.perform(dryRun(file)).getResponse()), "$.current_version").longValue();
    }

    // ---- 검증 ----

    @Test
    void 메모리_모드는_반영을_유지하지만_감사_조회는_빈_목록이고_ADMIN만_접근한다() throws Exception {
        assertError(new Client(mvc).perform(get("/api/audit-logs")).getResponse(), 401, "UNAUTHENTICATED");
        Client operator = loggedIn(OPERATOR_NO, "user1234");
        assertError(operator.perform(get("/api/audit-logs")).getResponse(), 403, "FORBIDDEN");
        Client admin = admin();
        byte[] changed = XlsxTestFiles.editSheet(export(admin), "agvs.json",
                XlsxTestFiles.setText(COMM, "메모리 감사 조회"));
        long version = currentVersion(admin, changed);
        assertThat(admin.perform(upload(changed).header("If-Match", String.valueOf(version)))
                .getResponse().getStatus()).isEqualTo(200);
        MockHttpServletResponse response = admin.perform(get("/api/audit-logs")).getResponse();
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(JsonPath.<Map<String, Object>>read(body(response), "$"))
                .containsOnlyKeys("items", "total").containsEntry("items", List.of()).containsEntry("total", 0);
        assertThat(currentVersion(admin, changed)).isEqualTo(version + 1);
    }

    @Test
    void 내보낸_파일을_검증하면_16개_시트가_조회_API와_같은_값으로_돌아온다() throws Exception {
        Client admin = admin();
        byte[] exported = export(admin);

        MockHttpServletResponse res = admin.perform(dryRun(exported)).getResponse();

        assertThat(res.getStatus()).isEqualTo(200);
        String body = body(res);
        assertThat(JsonPath.<Map<String, Object>>read(body, "$"))
                .containsOnlyKeys("ok", "errors", "warnings", "sheets", "current_version");
        assertThat(JsonPath.<Boolean>read(body, "$.ok")).isTrue();
        assertThat(JsonPath.<List<Object>>read(body, "$.errors")).isEmpty();
        assertThat(JsonPath.<List<Object>>read(body, "$.warnings")).isEmpty();
        assertThat(JsonPath.<List<String>>read(body, "$.sheets[*].sheet")).containsExactly(
                "zones", "nodes", "edges", "stations", "equipment", "tags", "agvs", "specs", "routing", "kits",
                "inventory_policy", "codes", "settings", "production_plan", "routes", "route_matrix");
        assertThat(JsonPath.<Map<String, Object>>read(body, "$.sheets[0]"))
                .containsOnlyKeys("sheet", "sheet_name", "columns", "rows");
        assertThat(JsonPath.<String>read(body, "$.sheets[0].sheet_name")).isEqualTo("구역");
        // 조회 API가 주는 행과 같다(열 이름, 숫자 자료형, 빈 칸 null)
        for (String sheet : List.of("zones", "nodes", "agvs", "routing", "settings")) {
            List<Object> uploaded = JsonPath.read(body, "$.sheets[?(@.sheet == '" + sheet + "')].rows[*]");
            List<Object> current = JsonPath.read(body(admin.perform(get("/api/master-data/" + sheet)).getResponse()),
                    "$.rows[*]");
            assertThat(uploaded).as(sheet).isEqualTo(current);
        }
    }

    @Test
    void 규칙을_어긴_파일은_200_ok_false와_시트_행_열_이유를_준다() throws Exception {
        Client admin = admin();
        byte[] bad = XlsxTestFiles.editSheet(export(admin), "agvs.json",
                XlsxTestFiles.setText(HOME_STATION, "ST-WAIT-X"));

        MockHttpServletResponse res = admin.perform(dryRun(bad)).getResponse();

        assertThat(res.getStatus()).isEqualTo(200);
        assertThat(JsonPath.<Boolean>read(body(res), "$.ok")).isFalse();
        List<Map<String, Object>> errors = JsonPath.read(body(res), "$.errors");
        assertThat(errors).singleElement().satisfies(e -> {
            assertThat(e).containsOnlyKeys("sheet", "row", "field", "reason");
            assertThat(e).containsEntry("sheet", "agvs").containsEntry("row", 2).containsEntry("field", "home_station");
        });
        assertThat(JsonPath.<List<Object>>read(body(res), "$.sheets")).hasSize(16); // 읽은 시트는 보여 준다
    }

    @Test
    void 검증은_버전_조회값_알림을_바꾸지_않는다() throws Exception {
        Client admin = admin();
        byte[] changed = XlsxTestFiles.editSheet(export(admin), "agvs.json",
                XlsxTestFiles.setText(COMM, "검증만"));
        String before = body(admin.perform(get("/api/master-data/agvs")).getResponse());

        long v1 = currentVersion(admin, changed);
        long v2 = currentVersion(admin, changed);

        assertThat(v2).isEqualTo(v1);
        assertThat(body(admin.perform(get("/api/master-data/agvs")).getResponse())).isEqualTo(before);
        verify(realtime, never()).publish(any(), any());
    }

    // ---- 반영 ----

    @Test
    void 검증한_버전으로_반영하면_새_버전이_조회에_보이고_알림이_한_번_나간다() throws Exception {
        Client admin = admin();
        byte[] changed = XlsxTestFiles.editSheet(export(admin), "agvs.json",
                XlsxTestFiles.setText(COMM, "반영함"));
        long version = currentVersion(admin, changed);

        MockHttpServletResponse res = admin.perform(upload(changed).header("If-Match", String.valueOf(version)))
                .getResponse();

        assertThat(res.getStatus()).as(body(res)).isEqualTo(200);
        assertThat(JsonPath.<Map<String, Object>>read(body(res), "$")).containsOnlyKeys("version", "applied_at", "changed");
        assertThat(JsonPath.<Number>read(body(res), "$.version").longValue()).isEqualTo(version + 1);
        assertThat(JsonPath.<String>read(body(res), "$.applied_at")).matches("\\d{4}-\\d\\d-\\d\\dT[0-9:.]+\\+09:00");
        assertThat(JsonPath.<Boolean>read(body(res), "$.changed")).isTrue();
        assertThat(JsonPath.<String>read(body(admin.perform(get("/api/master-data/agvs")).getResponse()),
                "$.rows[0].comm")).isEqualTo("반영함");
        ArgumentCaptor<Object> message = ArgumentCaptor.forClass(Object.class);
        verify(realtime).publish(eq(RealtimeChannels.MASTER_DATA), message.capture());
        assertThat(message.getValue()).isInstanceOfSatisfying(MasterDataChangedMessage.class,
                m -> assertThat(m.version()).isEqualTo(version + 1));

        // 같은 요청을 한 번 더: 버전이 이미 바뀌어 409, 버전은 그대로
        MockHttpServletResponse again = admin.perform(upload(changed).header("If-Match", "\"" + version + "\""))
                .getResponse();
        assertError(again, 409, "CONFLICT");
        assertThat(currentVersion(admin, changed)).isEqualTo(version + 1);
    }

    @Test
    void 검증과_반영_사이에_버전이_바뀌면_409이고_먼저_반영된_값을_지킨다() throws Exception {
        Client admin = admin();
        byte[] exported = export(admin);
        byte[] mine = XlsxTestFiles.editSheet(exported, "agvs.json",
                XlsxTestFiles.setText(COMM, "내 것"));
        byte[] theirs = XlsxTestFiles.editSheet(exported, "agvs.json",
                XlsxTestFiles.setText(COMM, "먼저 반영"));
        long seen = currentVersion(admin, mine);
        assertThat(admin.perform(upload(theirs).header("If-Match", String.valueOf(seen))).getResponse().getStatus())
                .isEqualTo(200);

        assertError(admin.perform(upload(mine).header("If-Match", String.valueOf(seen))).getResponse(), 409, "CONFLICT");
        assertThat(JsonPath.<String>read(body(admin.perform(get("/api/master-data/agvs")).getResponse()),
                "$.rows[0].comm")).isEqualTo("먼저 반영");
    }

    @Test
    void 반영의_검증_실패는_400_VALIDATION_ERROR이고_아무것도_바꾸지_않는다() throws Exception {
        Client admin = admin();
        byte[] bad = XlsxTestFiles.editSheet(export(admin), "agvs.json",
                XlsxTestFiles.setText(HOME_STATION, "ST-WAIT-X"));
        long version = currentVersion(admin, bad);

        MockHttpServletResponse res = admin.perform(upload(bad).header("If-Match", String.valueOf(version))).getResponse();

        assertError(res, 400, "VALIDATION_ERROR");
        assertThat(JsonPath.<List<Map<String, Object>>>read(body(res), "$.errors")).singleElement()
                .satisfies(e -> assertThat(e).containsEntry("sheet", "agvs").containsEntry("row", 2)
                        .containsEntry("field", "home_station"));
        assertThat(currentVersion(admin, bad)).isEqualTo(version);
        verify(realtime, never()).publish(any(), any());
    }

    @Test
    void If_Match가_없거나_형식이_틀리면_400이다() throws Exception {
        Client admin = admin();
        byte[] exported = export(admin);

        for (String header : new String[] {null, "abc", "W/\"1\"", "-1", "*"}) {
            var request = upload(exported);
            if (header != null) {
                request.header("If-Match", header);
            }
            MockHttpServletResponse res = admin.perform(request).getResponse();
            assertError(res, 400, "VALIDATION_ERROR");
            assertThat(JsonPath.<String>read(body(res), "$.errors[0].field")).isEqualTo("If-Match");
        }
    }

    // ---- 잘못된 업로드 (검증·반영 공통) ----

    @Test
    void 파일이_없거나_비었거나_xlsx가_아니거나_손상되면_400이다() throws Exception {
        Client admin = admin();
        byte[] exported = export(admin);
        Map<String, byte[]> files = Map.of(
                "빈 파일", new byte[0],
                "CSV", "plan_id,seq\n".getBytes(StandardCharsets.UTF_8),
                "잘린 xlsx", java.util.Arrays.copyOf(exported, 300));
        for (Map.Entry<String, byte[]> f : files.entrySet()) {
            for (boolean dry : new boolean[] {true, false}) {
                var request = dry ? dryRun(f.getValue()) : upload(f.getValue()).header("If-Match", "1");
                MockHttpServletResponse res = admin.perform(request).getResponse();
                assertError(res, 400, "VALIDATION_ERROR");
                assertThat(JsonPath.<String>read(body(res), "$.errors[0].field")).as(f.getKey()).isEqualTo("file");
            }
        }
        MockHttpServletResponse noFile = admin.perform(multipart("/api/master-data/imports").param("dry_run", "true"))
                .getResponse();
        assertError(noFile, 400, "VALIDATION_ERROR");
        assertThat(JsonPath.<String>read(body(noFile), "$.errors[0].field")).isEqualTo("file");
    }

    @Test
    void 파일이_5_MiB를_넘으면_413이다() throws Exception {
        Client admin = admin();
        byte[] tooLarge = new byte[5_242_881];

        assertError(admin.perform(dryRun(tooLarge)).getResponse(), 413, "PAYLOAD_TOO_LARGE");
        assertError(admin.perform(upload(tooLarge).header("If-Match", "1")).getResponse(), 413, "PAYLOAD_TOO_LARGE");
        // 딱 5 MiB는 크기 검사를 통과한다(내용이 xlsx가 아니라 400)
        assertError(admin.perform(dryRun(new byte[5_242_880])).getResponse(), 400, "VALIDATION_ERROR");
    }

    @Test
    void 내보내기_파일은_크기_제한보다_훨씬_작다() throws Exception {
        assertThat(export(admin()).length).isLessThan(5_242_880 / 10);
    }

    // ---- 권한 ----

    @Test
    void 로그인하지_않으면_401_OPERATOR는_403_CSRF가_없으면_403이다() throws Exception {
        Client admin = admin();
        byte[] exported = export(admin);

        Client anonymous = new Client(mvc);
        anonymous.fetchCsrf(); // CSRF가 먼저 검사되므로 토큰을 갖춰야 401을 본다
        assertError(anonymous.perform(dryRun(exported)).getResponse(), 401, "UNAUTHENTICATED");
        Client operator = loggedIn(OPERATOR_NO, "user1234");
        assertError(operator.perform(dryRun(exported)).getResponse(), 403, "FORBIDDEN");
        assertError(operator.perform(upload(exported).header("If-Match", "1")).getResponse(), 403, "FORBIDDEN");
        assertError(admin.performWithoutCsrf(dryRun(exported)).getResponse(), 403, "FORBIDDEN");
        verify(realtime, never()).publish(any(), any());
    }
}
