package com.sfaas3.team3.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.jayway.jsonpath.JsonPath;
import com.sfaas3.team3.support.ApiTestSupport;
import com.sfaas3.team3.support.ApiTestSupport.Client;
import com.sfaas3.team3.support.FakeUserRepositoryConfig;
import com.sfaas3.team3.user.domain.Role;
import com.sfaas3.team3.user.repository.InMemoryUserRepository;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.context.WebApplicationContext;

/**
 * GET /api/admin/users: 일반 사용자(USER) 계정 목록(계정당 한 줄, 현재 상태). ADMIN 전용.
 * 실제 Security 필터·세션·CSRF를 타고, DB만 메모리 Repository로 바꾼다(실제 SQL은 UserPostgresIntegrationTest).
 */
@SpringBootTest
@Import(FakeUserRepositoryConfig.class)
class AdminUserListApiTest {

    static final String ADMIN_NO = "00000001";

    @Autowired
    WebApplicationContext context;

    @Autowired
    InMemoryUserRepository repository;

    @Autowired
    PasswordEncoder passwordEncoder;

    MockMvc mvc;
    String hash;

    @BeforeEach
    void setUp() {
        mvc = ApiTestSupport.mockMvc(context);
        repository.clear();
        hash = passwordEncoder.encode("user1234");
        repository.seed(ADMIN_NO, passwordEncoder.encode("admin1234"), "관리자", Role.ADMIN, true);
    }

    // ---- 권한 ----

    @Test
    void 로그인하지_않으면_401_UNAUTHORIZED() throws Exception {
        MockHttpServletResponse response = new Client(mvc).perform(get("/api/admin/users")).getResponse();

        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(code(response)).isEqualTo("UNAUTHORIZED");
    }

    @Test
    void 일반_사용자는_403_FORBIDDEN() throws Exception {
        repository.seed("12345678", hash, "홍길동", Role.USER, true);
        Client user = loggedIn("12345678", "user1234");

        MockHttpServletResponse response = user.perform(get("/api/admin/users")).getResponse();

        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(code(response)).isEqualTo("FORBIDDEN");
    }

    // ---- 조회 ----

    @Test
    void 관리자는_USER_계정을_활성_비활성_모두_사번_오름차순으로_받고_관리자는_빠진다() throws Exception {
        repository.seed("12345678", hash, "홍길동", Role.USER, true);
        repository.seed("00012345", hash, "김영", Role.USER, false);
        repository.seed("00000002", hash, "이첫째", Role.USER, true);
        Client admin = loggedIn(ADMIN_NO, "admin1234");

        MockHttpServletResponse response = admin.perform(get("/api/admin/users")).getResponse();

        assertThat(response.getStatus()).isEqualTo(200);
        String body = response.getContentAsString();
        assertThat(JsonPath.<List<String>>read(body, "$.items[*].employeeNo"))
                .containsExactly("00000002", "00012345", "12345678");
        assertThat(JsonPath.<List<Boolean>>read(body, "$.items[*].active")).containsExactly(true, false, true);
        assertThat(JsonPath.<Integer>read(body, "$.page")).isZero();
        assertThat(JsonPath.<Integer>read(body, "$.size")).isEqualTo(20);
        assertThat(JsonPath.<Integer>read(body, "$.totalElements")).isEqualTo(3);
        assertThat(JsonPath.<Integer>read(body, "$.totalPages")).isEqualTo(1);
        assertThat(body).doesNotContain(ADMIN_NO).doesNotContain("password").doesNotContain("\"id\"")
                .doesNotContain("role").doesNotContain("createdBy");
    }

    @Test
    void 항목은_사번_이름_상태_등록일_마지막_로그인만_있고_로그인_이력이_없으면_null() throws Exception {
        repository.seed("00012345", hash, "김영", Role.USER, true);
        repository.seed("12345678", hash, "홍길동", Role.USER, true);
        assertThat(new Client(mvc).login("12345678", "user1234").getResponse().getStatus()).isEqualTo(200);
        Client admin = loggedIn(ADMIN_NO, "admin1234");

        String body = admin.perform(get("/api/admin/users")).getResponse().getContentAsString();

        Map<String, Object> never = JsonPath.read(body, "$.items[0]");
        assertThat(never).containsOnlyKeys("employeeNo", "name", "active", "createdAt", "lastLoginAt");
        assertThat(never.get("employeeNo")).isEqualTo("00012345");
        assertThat(never.get("name")).isEqualTo("김영");
        assertThat(never.get("lastLoginAt")).isNull();
        // 시각은 시간대(오프셋)를 포함한 ISO-8601 문자열이다. KST 변환은 화면에서 한다.
        assertThat(OffsetDateTime.parse((String) never.get("createdAt"))).isNotNull();

        Map<String, Object> loggedIn = JsonPath.read(body, "$.items[1]");
        assertThat(OffsetDateTime.parse((String) loggedIn.get("lastLoginAt"))).isNotNull();
    }

    @Test
    void USER_계정이_없으면_빈_목록() throws Exception {
        Client admin = loggedIn(ADMIN_NO, "admin1234");

        MockHttpServletResponse response = admin.perform(get("/api/admin/users")).getResponse();

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(JsonPath.parse(response.getContentAsString()).<Map<String, Object>>read("$"))
                .containsExactlyInAnyOrderEntriesOf(Map.of("items", List.of(), "page", 0, "size", 20,
                        "totalElements", 0, "totalPages", 0));
    }

    @Test
    void 페이지를_나눠_사번_순서대로_돌려주고_범위_밖_페이지는_빈_항목() throws Exception {
        for (String no : List.of("00000005", "00000003", "00000004", "00000002", "00000006")) {
            repository.seed(no, hash, "사용자" + no.charAt(7), Role.USER, true);
        }
        Client admin = loggedIn(ADMIN_NO, "admin1234");

        assertThat(employeeNos(page(admin, 0, 2))).containsExactly("00000002", "00000003");
        assertThat(employeeNos(page(admin, 1, 2))).containsExactly("00000004", "00000005");
        String last = page(admin, 2, 2);
        assertThat(employeeNos(last)).containsExactly("00000006");
        assertThat(JsonPath.<Integer>read(last, "$.page")).isEqualTo(2);
        assertThat(JsonPath.<Integer>read(last, "$.size")).isEqualTo(2);
        assertThat(JsonPath.<Integer>read(last, "$.totalElements")).isEqualTo(5);
        assertThat(JsonPath.<Integer>read(last, "$.totalPages")).isEqualTo(3);

        String beyond = page(admin, 3, 2);
        assertThat(employeeNos(beyond)).isEmpty();
        assertThat(JsonPath.<Integer>read(beyond, "$.totalElements")).isEqualTo(5);
        // 최대 크기 100까지 허용
        assertThat(employeeNos(page(admin, 0, 100))).hasSize(5);
    }

    @Test
    void 잘못된_page_size는_400_VALIDATION_ERROR() throws Exception {
        Client admin = loggedIn(ADMIN_NO, "admin1234");

        for (String query : List.of("page=-1", "size=0", "size=101", "page=abc", "size=x", "page=99999999999")) {
            MockHttpServletResponse response = admin.perform(get("/api/admin/users?" + query)).getResponse();
            assertThat(response.getStatus()).as(query).isEqualTo(400);
            assertThat(code(response)).as(query).isEqualTo("VALIDATION_ERROR");
            assertThat(JsonPath.<String>read(response.getContentAsString(), "$.message")).as(query).isNotBlank();
        }
    }

    @Test
    void 이미_저장된_계정은_다시_로그인해도_보이고_발급_상태변경이_다음_조회에_반영된다() throws Exception {
        repository.seed("12345678", hash, "홍길동", Role.USER, true);
        Client admin = loggedIn(ADMIN_NO, "admin1234");
        assertThat(employeeNos(page(admin, 0, 20))).containsExactly("12345678");

        // 새로고침(같은 세션으로 다시 조회)·재로그인 뒤에도 그대로 보인다.
        assertThat(employeeNos(page(admin, 0, 20))).containsExactly("12345678");
        admin.perform(post("/api/auth/logout"));
        admin = loggedIn(ADMIN_NO, "admin1234");
        assertThat(employeeNos(page(admin, 0, 20))).containsExactly("12345678");

        assertThat(admin.perform(post("/api/admin/users").contentType(MediaType.APPLICATION_JSON)
                .content("{\"employeeNo\":\"00012345\",\"name\":\"김영\",\"password\":\"user5678\"}"))
                .getResponse().getStatus()).isEqualTo(201);
        assertThat(admin.perform(patch("/api/admin/users/12345678/active").contentType(MediaType.APPLICATION_JSON)
                .content("{\"active\":false}")).getResponse().getStatus()).isEqualTo(200);

        String body = page(admin, 0, 20);
        assertThat(employeeNos(body)).containsExactly("00012345", "12345678");
        assertThat(JsonPath.<List<Boolean>>read(body, "$.items[*].active")).containsExactly(true, false);
        assertThat(JsonPath.<Integer>read(body, "$.totalElements")).isEqualTo(2);
    }

    // ---- 도구 ----

    Client loggedIn(String employeeNo, String password) throws Exception {
        Client client = new Client(mvc);
        assertThat(client.login(employeeNo, password).getResponse().getStatus()).isEqualTo(200);
        return client;
    }

    String page(Client client, int page, int size) throws Exception {
        MockHttpServletResponse response = client.perform(get("/api/admin/users")
                .param("page", String.valueOf(page)).param("size", String.valueOf(size))).getResponse();
        assertThat(response.getStatus()).isEqualTo(200);
        return response.getContentAsString();
    }

    static List<String> employeeNos(String body) {
        return JsonPath.read(body, "$.items[*].employeeNo");
    }

    static String code(MockHttpServletResponse response) throws Exception {
        return JsonPath.read(response.getContentAsString(), "$.code");
    }
}
