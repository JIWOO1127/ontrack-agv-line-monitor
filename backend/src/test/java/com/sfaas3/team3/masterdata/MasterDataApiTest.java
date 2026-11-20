package com.sfaas3.team3.masterdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.jayway.jsonpath.JsonPath;
import com.sfaas3.team3.support.ApiTestSupport;
import com.sfaas3.team3.support.ApiTestSupport.Client;
import com.sfaas3.team3.support.FakeUserRepositoryConfig;
import com.sfaas3.team3.user.domain.Role;
import com.sfaas3.team3.user.repository.InMemoryUserRepository;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.context.WebApplicationContext;

/**
 * GET /api/master-data/{sheet} (interface.md §4, 권한 §5: OPERATOR 이상). 기준정보는 시작 검사를 통과한
 * docs/design/master-data/*.json이다(load-to-db=false 기본값 → 메모리에서 읽음).
 */
@SpringBootTest
@Import(FakeUserRepositoryConfig.class)
class MasterDataApiTest {

    static final String ADMIN_NO = "00000001";
    static final String OPERATOR_NO = "12345678";

    @Autowired
    WebApplicationContext context;

    @Autowired
    InMemoryUserRepository repository;

    @Autowired
    PasswordEncoder passwordEncoder;

    MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = ApiTestSupport.mockMvc(context);
        repository.clear();
        repository.seed(ADMIN_NO, passwordEncoder.encode("admin1234"), "관리자", Role.ADMIN, true);
        repository.seed(OPERATOR_NO, passwordEncoder.encode("user1234"), "홍길동", Role.OPERATOR, true);
    }

    Client loggedIn(String employeeNo, String password) throws Exception {
        Client client = new Client(mvc);
        assertThat(client.login(employeeNo, password).getResponse().getStatus()).isEqualTo(200);
        return client;
    }

    // ---- 정상 조회 ----

    @Test
    void OPERATOR는_노드_시트_전체를_시트_순서대로_받는다() throws Exception {
        MockHttpServletResponse res = loggedIn(OPERATOR_NO, "user1234")
                .perform(get("/api/master-data/nodes")).getResponse();

        assertThat(res.getStatus()).isEqualTo(200);
        assertThat(res.getContentType()).startsWith("application/json");
        String body = res.getContentAsString();
        Map<String, Object> top = JsonPath.read(body, "$");
        assertThat(top).containsOnlyKeys("sheet", "sheet_name", "rows");
        assertThat(JsonPath.<String>read(body, "$.sheet")).isEqualTo("nodes");
        assertThat(JsonPath.<String>read(body, "$.sheet_name")).isEqualTo("노드");
        assertThat(JsonPath.<List<Object>>read(body, "$.rows")).hasSize(46);
        Map<String, Object> expected = new java.util.HashMap<>(Map.of("node_id", "N_WH", "x", 8, "y", 39.4,
                "kind", "aisle", "network", "부품"));
        expected.put("label", null); // 빈 칸은 null 그대로(키를 빼지 않는다)
        expected.put("station_id", null);
        assertThat(JsonPath.<Map<String, Object>>read(body, "$.rows[0]")).containsExactlyInAnyOrderEntriesOf(expected);
    }

    @Test
    void 구역은_3D가_쓰는_좌표_크기_종류를_시트_값_그대로_준다() throws Exception {
        String body = loggedIn(OPERATOR_NO, "user1234")
                .perform(get("/api/master-data/zones")).getResponse().getContentAsString();

        assertThat(JsonPath.<List<Object>>read(body, "$.rows")).hasSize(19);
        Map<String, Object> m1 = JsonPath.<List<Map<String, Object>>>read(body, "$.rows[?(@.zone_id == 'M1')]").getFirst();
        assertThat(m1).containsEntry("x", 16.4).containsEntry("y", 1.4).containsEntry("w", 17.2)
                .containsEntry("h", 10).containsEntry("zone_type", "컨베이어");
    }

    @Test
    void ADMIN과_OPERATOR는_추가된_라우팅과_운영_기준을_조회한다() throws Exception {
        for (Client client : List.of(loggedIn(ADMIN_NO, "admin1234"), loggedIn(OPERATOR_NO, "user1234"))) {
            MockHttpServletResponse routing = client.perform(get("/api/master-data/routing")).getResponse();
            assertThat(routing.getStatus()).isEqualTo(200);
            assertThat(JsonPath.<List<Integer>>read(routing.getContentAsString(), "$.rows[*].seq"))
                    .containsExactly(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12);

            MockHttpServletResponse settings = client.perform(get("/api/master-data/settings")).getResponse();
            assertThat(settings.getStatus()).isEqualTo(200);
            assertThat(JsonPath.<List<String>>read(settings.getContentAsString(), "$.rows[*].item"))
                    .contains("정격 택트", "현재 택트 (약)", "통신 끊김 판정 시간");
        }
    }

    @Test
    void ADMIN도_기존_허용_시트를_조회할_수_있다() throws Exception {
        Client admin = loggedIn(ADMIN_NO, "admin1234");
        Map<String, Integer> rowCounts = Map.of("zones", 19, "stations", 22, "nodes", 46, "edges", 44,
                "routes", 15, "equipment", 23, "agvs", 6, "specs", 4, "codes", 50);

        for (Map.Entry<String, Integer> e : rowCounts.entrySet()) {
            MockHttpServletResponse res = admin.perform(get("/api/master-data/" + e.getKey())).getResponse();
            assertThat(res.getStatus()).as(e.getKey()).isEqualTo(200);
            assertThat(JsonPath.<List<Object>>read(res.getContentAsString(), "$.rows")).as(e.getKey())
                    .hasSize(e.getValue());
        }
    }

    @Test
    void 같은_요청을_두_번_해도_같은_응답이다() throws Exception {
        Client operator = loggedIn(OPERATOR_NO, "user1234");

        String first = operator.perform(get("/api/master-data/edges")).getResponse().getContentAsString();
        String second = operator.perform(get("/api/master-data/edges")).getResponse().getContentAsString();

        assertThat(second).isEqualTo(first);
    }

    // ---- 지원하지 않는 시트 ----

    @Test
    void 모르는_시트와_허용하지_않은_시트는_404_NOT_FOUND이고_입력값을_돌려주지_않는다() throws Exception {
        Client operator = loggedIn(OPERATOR_NO, "user1234");

        for (String sheet : List.of("no-such-sheet", "kits", "tags", "zones.json", "ZONES", "imports")) {
            MockHttpServletResponse res = operator.perform(get("/api/master-data/" + sheet)).getResponse();
            assertError(res, 404, "NOT_FOUND");
            assertThat(res.getContentAsString()).as(sheet).doesNotContain(sheet);
        }
    }

    // ---- 권한 (interface.md §5) ----

    @Test
    void 로그인하지_않으면_401_UNAUTHENTICATED() throws Exception {
        Client anonymous = new Client(mvc);

        assertError(anonymous.perform(get("/api/master-data/nodes")).getResponse(), 401, "UNAUTHENTICATED");
        assertError(anonymous.perform(get("/api/master-data/no-such-sheet")).getResponse(), 401, "UNAUTHENTICATED");
    }

    @Test
    void 기준정보_업로드는_계속_ADMIN만_권한_확인을_통과한다() throws Exception {
        // OPERATOR는 보안 필터에서 403, ADMIN은 필터를 통과해 컨트롤러에 닿는다.
        // T3-24에서 업로드(C04)가 생겨 ADMIN 결과가 405(경로 없음)에서 415(multipart가 아님)로 바뀌었다.
        // 업로드 자체의 시험은 MasterDataImportApiTest
        assertError(loggedIn(OPERATOR_NO, "user1234").perform(post("/api/master-data/imports")).getResponse(),
                403, "FORBIDDEN");
        assertError(loggedIn(ADMIN_NO, "admin1234").perform(post("/api/master-data/imports")).getResponse(),
                415, "VALIDATION_ERROR");
    }

    static void assertError(MockHttpServletResponse res, int status, String code) throws Exception {
        assertThat(res.getStatus()).isEqualTo(status);
        Map<String, Object> body = JsonPath.read(res.getContentAsString(), "$");
        assertThat(body).containsOnlyKeys("status", "code", "message", "errors", "ts");
        assertThat(body.get("status")).isEqualTo(status);
        assertThat(body.get("code")).isEqualTo(code);
        assertThat((List<?>) body.get("errors")).isEmpty();
        assertThat((String) body.get("ts")).endsWith("+09:00");
    }
}
