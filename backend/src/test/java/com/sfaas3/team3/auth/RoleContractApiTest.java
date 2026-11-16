package com.sfaas3.team3.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.jayway.jsonpath.JsonPath;
import com.sfaas3.team3.support.ApiTestSupport;
import com.sfaas3.team3.support.ApiTestSupport.Client;
import com.sfaas3.team3.support.FakeUserRepositoryConfig;
import com.sfaas3.team3.user.domain.Role;
import com.sfaas3.team3.user.repository.InMemoryUserRepository;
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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.context.WebApplicationContext;

/**
 * 역할 2개(OPERATOR, ADMIN) 권한 계약(interface.md §4 REST 표, §5 권한표)을 요청별로 확인한다.
 * 로그인 안 함 = 401 UNAUTHENTICATED, 권한 없음 = 403 FORBIDDEN, 둘 다 §6 오류 형식.
 */
@SpringBootTest
@Import(FakeUserRepositoryConfig.class)
class RoleContractApiTest {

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

    // ---- 역할 이름 ----

    @Test
    void ADMIN이_발급한_계정은_OPERATOR이고_로그인과_me도_OPERATOR를_돌려준다() throws Exception {
        Client admin = loggedIn(ADMIN_NO, "admin1234");
        MockHttpServletResponse created = admin.perform(createUser("00012345")).getResponse();
        assertThat(created.getStatus()).isEqualTo(201);
        assertThat(JsonPath.<String>read(created.getContentAsString(), "$.role")).isEqualTo("OPERATOR");

        Client operator = new Client(mvc);
        MockHttpServletResponse login = operator.login("00012345", "user5678").getResponse();
        MockHttpServletResponse me = operator.perform(get("/api/auth/me")).getResponse();

        assertThat(JsonPath.<String>read(login.getContentAsString(), "$.role")).isEqualTo("OPERATOR");
        assertThat(JsonPath.<Map<String, Object>>read(me.getContentAsString(), "$"))
                .containsExactlyInAnyOrderEntriesOf(Map.of("employee_no", "00012345", "name", "신규", "role", "OPERATOR"));
        assertThat(JsonPath.<String>read(
                admin.perform(get("/api/auth/me")).getResponse().getContentAsString(), "$.role")).isEqualTo("ADMIN");
    }

    // ---- /api/users 요청별 권한: ADMIN만 ----

    @Test
    void 로그인하지_않으면_사용자_API는_모두_401() throws Exception {
        Client anonymous = new Client(mvc);
        anonymous.fetchCsrf();

        for (MockHttpServletRequestBuilder request : userApiRequests()) {
            assertError(anonymous.perform(request).getResponse(), 401, "UNAUTHENTICATED");
        }
    }

    @Test
    void OPERATOR는_사용자_API를_모두_403이고_데이터는_바뀌지_않는다() throws Exception {
        Client operator = loggedIn(OPERATOR_NO, "user1234");

        for (MockHttpServletRequestBuilder request : userApiRequests()) {
            assertError(operator.perform(request).getResponse(), 403, "FORBIDDEN");
        }
        assertThat(repository.findByEmployeeNo("00012345")).isEmpty();
        assertThat(repository.findByEmployeeNo(OPERATOR_NO).orElseThrow().active()).isTrue();
    }

    @Test
    void ADMIN은_사용자_목록_발급_상태_변경을_할_수_있다() throws Exception {
        Client admin = loggedIn(ADMIN_NO, "admin1234");

        assertThat(admin.perform(get("/api/users")).getResponse().getStatus()).isEqualTo(200);
        assertThat(admin.perform(createUser("00012345")).getResponse().getStatus()).isEqualTo(201);
        assertThat(admin.perform(setActive(OPERATOR_NO, false)).getResponse().getStatus()).isEqualTo(200);
    }

    // ---- OPERATOR 이상이면 되는 API ----

    @Test
    void OPERATOR와_ADMIN은_me를_부를_수_있고_로그인하지_않으면_401() throws Exception {
        assertThat(loggedIn(OPERATOR_NO, "user1234").perform(get("/api/auth/me")).getResponse().getStatus())
                .isEqualTo(200);
        assertThat(loggedIn(ADMIN_NO, "admin1234").perform(get("/api/auth/me")).getResponse().getStatus())
                .isEqualTo(200);
        assertError(new Client(mvc).perform(get("/api/auth/me")).getResponse(), 401, "UNAUTHENTICATED");
    }

    // ---- 오류 형식이 계약을 벗어나기 쉬운 경로 ----

    @Test
    void 지원하지_않는_메서드와_본문_형식도_오류_형식을_지킨다() throws Exception {
        Client admin = loggedIn(ADMIN_NO, "admin1234");

        MockHttpServletResponse method = admin.perform(put("/api/users")).getResponse();
        MockHttpServletResponse mediaType = admin.perform(post("/api/users")
                .contentType(MediaType.TEXT_PLAIN).content("x")).getResponse();

        assertError(method, 405, "METHOD_NOT_ALLOWED");
        assertThat(mediaType.getStatus()).isEqualTo(415);
        assertShape(mediaType, 415);
    }

    // ---- 도구 ----

    MockHttpServletRequestBuilder[] userApiRequests() {
        return new MockHttpServletRequestBuilder[] {get("/api/users"), createUser("00012345"),
                setActive(OPERATOR_NO, false)};
    }

    static MockHttpServletRequestBuilder createUser(String employeeNo) {
        return post("/api/users").contentType(MediaType.APPLICATION_JSON)
                .content("{\"employee_no\":\"" + employeeNo + "\",\"name\":\"신규\",\"password\":\"user5678\"}");
    }

    static MockHttpServletRequestBuilder setActive(String employeeNo, boolean active) {
        return patch("/api/users/" + employeeNo).contentType(MediaType.APPLICATION_JSON)
                .content("{\"active\":" + active + "}");
    }

    Client loggedIn(String employeeNo, String password) throws Exception {
        Client client = new Client(mvc);
        assertThat(client.login(employeeNo, password).getResponse().getStatus()).isEqualTo(200);
        return client;
    }

    static void assertError(MockHttpServletResponse response, int status, String code) throws Exception {
        assertThat(response.getStatus()).isEqualTo(status);
        assertShape(response, status);
        assertThat(JsonPath.<String>read(response.getContentAsString(), "$.code")).isEqualTo(code);
    }

    static void assertShape(MockHttpServletResponse response, int status) throws Exception {
        Map<String, Object> body = JsonPath.read(response.getContentAsString(), "$");
        assertThat(body).containsOnlyKeys("status", "code", "message", "errors", "ts");
        assertThat(body.get("status")).isEqualTo(status);
        assertThat((String) body.get("ts")).endsWith("+09:00");
    }
}
