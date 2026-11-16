package com.sfaas3.team3.common.exception;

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
 * 모든 REST 오류가 계약(docs/design/interface.md §6) 한 가지 형식인지 확인한다:
 * {"status":401,"code":"...","message":"...","errors":[],"ts":"...+09:00"}.
 * 전역 예외 처리기뿐 아니라 Spring Security 필터가 직접 쓰는 401·403(인증 없음, 권한 없음, CSRF, 회수된 세션)도 본다.
 */
@SpringBootTest
@Import(FakeUserRepositoryConfig.class)
class ErrorResponseApiTest {

    static final String TS_KST = "\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(\\.\\d{1,9})?\\+09:00";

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
        repository.seed("00000001", passwordEncoder.encode("admin1234"), "관리자", Role.ADMIN, true);
        repository.seed("12345678", passwordEncoder.encode("user1234"), "홍길동", Role.OPERATOR, true);
    }

    @Test
    void Security_401_로그인하지_않음() throws Exception {
        MockHttpServletResponse response = new Client(mvc).perform(get("/api/auth/me")).getResponse();

        assertError(response, 401, "UNAUTHENTICATED");
    }

    @Test
    void Security_403_OPERATOR가_관리자_API() throws Exception {
        Client operator = loggedIn("12345678", "user1234");

        assertError(operator.perform(get("/api/users")).getResponse(), 403, "FORBIDDEN");
    }

    @Test
    void Security_403_CSRF_토큰_없음() throws Exception {
        MockHttpServletResponse response = new Client(mvc).performWithoutCsrf(post("/api/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"employee_no\":\"00000001\",\"password\":\"admin1234\"}")).getResponse();

        assertError(response, 403, "FORBIDDEN");
    }

    @Test
    void Security_401_관리자가_회수한_세션() throws Exception {
        Client operator = loggedIn("12345678", "user1234");
        Client admin = loggedIn("00000001", "admin1234");
        assertThat(admin.perform(patch("/api/users/12345678").contentType(MediaType.APPLICATION_JSON)
                .content("{\"active\":false}")).getResponse().getStatus()).isEqualTo(200);

        assertError(operator.perform(get("/api/auth/me")).getResponse(), 401, "UNAUTHENTICATED");
    }

    @Test
    void 요청_본문_검증_오류는_400이고_errors에_snake_case_필드와_이유가_있다() throws Exception {
        MockHttpServletResponse response = new Client(mvc).login("1234", "user1234").getResponse();

        assertError(response, 400, "VALIDATION_ERROR");
        List<Map<String, Object>> errors = JsonPath.read(response.getContentAsString(), "$.errors");
        assertThat(errors).hasSize(1);
        assertThat(errors.getFirst()).containsOnlyKeys("field", "reason");
        assertThat(errors.getFirst().get("field")).isEqualTo("employee_no");
        assertThat((String) errors.getFirst().get("reason")).isNotBlank();
        // 입력값은 응답에 넣지 않는다.
        assertThat(response.getContentAsString()).doesNotContain("user1234");
    }

    @Test
    void 쿼리_파라미터_범위_오류와_형식_오류도_errors에_필드가_있다() throws Exception {
        Client admin = loggedIn("00000001", "admin1234");

        for (String query : List.of("page=-1", "page=abc", "size=101")) {
            MockHttpServletResponse response = admin.perform(get("/api/users?" + query)).getResponse();
            assertError(response, 400, "VALIDATION_ERROR");
            String field = query.substring(0, query.indexOf('='));
            assertThat(JsonPath.<List<String>>read(response.getContentAsString(), "$.errors[*].field"))
                    .as(query).containsExactly(field);
        }
    }

    @Test
    void 비즈니스_오류_409와_로그인_실패_401은_errors가_비어_있다() throws Exception {
        Client admin = loggedIn("00000001", "admin1234");
        MockHttpServletResponse duplicate = admin.perform(post("/api/users").contentType(MediaType.APPLICATION_JSON)
                .content("{\"employee_no\":\"12345678\",\"name\":\"중복\",\"password\":\"user1234\"}")).getResponse();
        MockHttpServletResponse wrong = new Client(mvc).login("12345678", "wrong1234").getResponse();

        assertError(duplicate, 409, "USER_ALREADY_EXISTS");
        assertError(wrong, 401, "INVALID_CREDENTIALS");
    }

    @Test
    void 없는_주소는_404_NOT_FOUND() throws Exception {
        Client operator = loggedIn("12345678", "user1234");

        assertError(operator.perform(get("/api/does-not-exist")).getResponse(), 404, "NOT_FOUND");
    }

    // ---- 도구 ----

    Client loggedIn(String employeeNo, String password) throws Exception {
        Client client = new Client(mvc);
        assertThat(client.login(employeeNo, password).getResponse().getStatus()).isEqualTo(200);
        return client;
    }

    static void assertError(MockHttpServletResponse response, int status, String code) throws Exception {
        assertThat(response.getStatus()).isEqualTo(status);
        assertThat(response.getContentType()).startsWith(MediaType.APPLICATION_JSON_VALUE);
        Map<String, Object> body = JsonPath.read(response.getContentAsString(), "$");
        assertThat(body).containsOnlyKeys("status", "code", "message", "errors", "ts");
        assertThat(body.get("status")).isEqualTo(status);
        assertThat(body.get("code")).isEqualTo(code);
        assertThat((String) body.get("message")).isNotBlank();
        assertThat(body.get("errors")).isInstanceOf(List.class);
        if (!"VALIDATION_ERROR".equals(code)) {
            assertThat((List<?>) body.get("errors")).isEmpty();
        }
        assertThat((String) body.get("ts")).matches(TS_KST);
    }
}
