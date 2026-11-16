package com.sfaas3.team3.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.jayway.jsonpath.JsonPath;
import com.sfaas3.team3.support.ApiTestSupport;
import com.sfaas3.team3.support.ApiTestSupport.Client;
import com.sfaas3.team3.support.FakeUserRepositoryConfig;
import com.sfaas3.team3.user.domain.Role;
import com.sfaas3.team3.user.repository.InMemoryUserRepository;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.context.WebApplicationContext;

/**
 * POST /api/auth/logout. 컨트롤러가 아니라 SecurityConfig의 LogoutFilter가 처리한다(CSRF 필요, 204).
 * 로그아웃한 세션(같은 쿠키)으로 보호 API를 부르면 401 UNAUTHENTICATED여야 한다.
 */
@SpringBootTest
@Import(FakeUserRepositoryConfig.class)
class LogoutApiTest {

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
    void 로그아웃은_204이고_세션_쿠키와_CSRF_쿠키를_지운다() throws Exception {
        Client operator = loggedIn("12345678", "user1234");

        MvcResult logout = operator.perform(post("/api/auth/logout"));

        assertThat(logout.getResponse().getStatus()).isEqualTo(204);
        assertThat(logout.getResponse().getContentAsString()).isEmpty();
        Cookie session = ApiTestSupport.lastCookie(logout, "JSESSIONID");
        Cookie csrf = ApiTestSupport.lastCookie(logout, ApiTestSupport.CSRF_COOKIE);
        assertThat(session).isNotNull();
        assertThat(session.getMaxAge()).isZero();
        assertThat(csrf).isNotNull();
        assertThat(csrf.getMaxAge()).isZero();
    }

    @Test
    void 로그아웃한_세션으로_보호_API를_부르면_401_UNAUTHENTICATED() throws Exception {
        Client operator = loggedIn("12345678", "user1234");
        Client admin = loggedIn("00000001", "admin1234");

        assertThat(operator.perform(post("/api/auth/logout")).getResponse().getStatus()).isEqualTo(204);
        assertThat(admin.perform(post("/api/auth/logout")).getResponse().getStatus()).isEqualTo(204);

        assertUnauthenticated(operator.perform(get("/api/auth/me")).getResponse());
        assertUnauthenticated(admin.perform(get("/api/users")).getResponse());
        // 다시 로그인하면 된다(관리자 1세션 제한도 로그아웃으로 풀린다).
        assertThat(new Client(mvc).login("00000001", "admin1234").getResponse().getStatus()).isEqualTo(200);
    }

    @Test
    void CSRF_토큰_없는_로그아웃은_403이고_세션은_그대로() throws Exception {
        Client operator = loggedIn("12345678", "user1234");

        MockHttpServletResponse response = operator.performWithoutCsrf(post("/api/auth/logout")).getResponse();

        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(code(response)).isEqualTo("FORBIDDEN");
        assertThat(operator.perform(get("/api/auth/me")).getResponse().getStatus()).isEqualTo(200);
    }

    Client loggedIn(String employeeNo, String password) throws Exception {
        Client client = new Client(mvc);
        assertThat(client.login(employeeNo, password).getResponse().getStatus()).isEqualTo(200);
        return client;
    }

    static void assertUnauthenticated(MockHttpServletResponse response) throws Exception {
        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(code(response)).isEqualTo("UNAUTHENTICATED");
    }

    static String code(MockHttpServletResponse response) throws Exception {
        return JsonPath.read(response.getContentAsString(), "$.code");
    }
}
