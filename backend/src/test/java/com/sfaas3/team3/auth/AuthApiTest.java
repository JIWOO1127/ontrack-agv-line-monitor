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
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.context.WebApplicationContext;

/** /api/auth/** API 테스트. 실제 Security 필터·세션·CSRF를 타고, DB만 메모리 Repository로 바꾼다. */
@SpringBootTest
@Import(FakeUserRepositoryConfig.class)
class AuthApiTest {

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
        repository.seed("22222222", passwordEncoder.encode("user1234"), "퇴사자", Role.OPERATOR, false);
    }

    // ---- CSRF ----

    @Test
    void csrf_토큰은_인증_없이_받고_본문_토큰이_쿠키_값과_같다() throws Exception {
        MvcResult result = mvc.perform(get("/api/auth/csrf")).andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        Map<String, Object> body = json(result);
        assertThat(body).containsOnlyKeys("header_name", "parameter_name", "token");
        assertThat(body.get("header_name")).isEqualTo("X-XSRF-TOKEN");
        assertThat(body.get("parameter_name")).isEqualTo("_csrf");
        assertThat(ApiTestSupport.lastCookie(result, "XSRF-TOKEN").getValue()).isEqualTo(body.get("token"));
    }

    @Test
    void CSRF_토큰_없는_로그인과_로그아웃은_403() throws Exception {
        Client client = new Client(mvc);
        MockHttpServletResponse login = client.performWithoutCsrf(post("/api/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"employee_no\":\"00000001\",\"password\":\"admin1234\"}")).getResponse();
        assertThat(login.getStatus()).isEqualTo(403);
        assertThat(json(login).get("code")).isEqualTo("FORBIDDEN");

        client.login("00000001", "admin1234");
        MockHttpServletResponse logout = client.performWithoutCsrf(post("/api/auth/logout")).getResponse();
        assertThat(logout.getStatus()).isEqualTo(403);
        // 로그아웃이 거부됐으므로 세션은 그대로 살아 있다.
        assertThat(client.perform(get("/api/auth/me")).getResponse().getStatus()).isEqualTo(200);
    }

    // ---- 로그인 성공 ----

    @Test
    void ADMIN_로그인_성공_응답은_사번_이름_역할만() throws Exception {
        MvcResult result = new Client(mvc).login("00000001", "admin1234");

        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        assertThat(json(result)).containsExactlyInAnyOrderEntriesOf(
                Map.of("employee_no", "00000001", "name", "관리자", "role", "ADMIN"));
        assertNoPasswordFields(result);
        assertThat(repository.findByEmployeeNo("00000001").orElseThrow().lastLoginAt()).isNotNull();
    }

    @Test
    void USER_로그인_성공() throws Exception {
        MvcResult result = new Client(mvc).login("12345678", "user1234");

        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        assertThat(json(result)).containsExactlyInAnyOrderEntriesOf(
                Map.of("employee_no", "12345678", "name", "홍길동", "role", "OPERATOR"));
        assertNoPasswordFields(result);
    }

    @Test
    void 로그인_후_같은_세션으로_me를_부르면_인증이_유지된다() throws Exception {
        Client client = new Client(mvc);
        client.login("12345678", "user1234");

        MvcResult me = client.perform(get("/api/auth/me"));

        assertThat(me.getResponse().getStatus()).isEqualTo(200);
        assertThat(json(me)).containsExactlyInAnyOrderEntriesOf(
                Map.of("employee_no", "12345678", "name", "홍길동", "role", "OPERATOR"));
        assertNoPasswordFields(me);
    }

    @Test
    void 로그인하면_세션_ID가_바뀐다() throws Exception {
        Client client = new Client(mvc);
        client.fetchCsrf();
        String before = client.session().getId();

        client.login("12345678", "user1234");

        assertThat(client.session().getId()).isNotEqualTo(before);
        assertThat(client.perform(get("/api/auth/me")).getResponse().getStatus()).isEqualTo(200);
    }

    @Test
    void 로그인하면_CSRF_토큰이_새로_발급된다() throws Exception {
        Client client = new Client(mvc);
        String before = client.fetchCsrf();

        client.login("12345678", "user1234");

        assertThat(client.csrfToken()).isNotNull().isNotEqualTo(before);
        // 새 토큰으로 변경 요청이 된다.
        assertThat(client.perform(post("/api/auth/logout")).getResponse().getStatus()).isEqualTo(204);
    }

    // ---- 로그인 실패 ----

    @Test
    void 없는_사번_틀린_비밀번호는_비활성_계정이어도_외부에서_같은_오류() throws Exception {
        MockHttpServletResponse unknown = new Client(mvc).login("99999999", "user1234").getResponse();
        MockHttpServletResponse wrongPassword = new Client(mvc).login("12345678", "wrong1234").getResponse();
        MockHttpServletResponse disabled = new Client(mvc).login("22222222", "wrong1234").getResponse();

        for (MockHttpServletResponse response : new MockHttpServletResponse[] {unknown, wrongPassword, disabled}) {
            assertThat(response.getStatus()).isEqualTo(401);
            assertThat(json(response)).containsAllEntriesOf(Map.of("status", 401,
                    "code", "INVALID_CREDENTIALS", "message", "사번 또는 비밀번호가 올바르지 않습니다."));
        }
        // 응답 시각(ts)만 다르고 나머지는 같아야 밖에서 구별할 수 없다.
        assertThat(withoutTs(wrongPassword)).isEqualTo(withoutTs(unknown)).isEqualTo(withoutTs(disabled));
    }

    @Test
    void 비활성_계정에_비밀번호가_맞으면_401_ACCOUNT_DEACTIVATED_세션과_마지막_로그인은_그대로() throws Exception {
        Client client = new Client(mvc);
        client.fetchCsrf();
        String sessionBefore = client.session().getId();

        MockHttpServletResponse response = client.login("22222222", "user1234").getResponse();

        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(json(response)).containsAllEntriesOf(Map.of("status", 401,
                "code", "ACCOUNT_DEACTIVATED", "message", "비활성화 된 계정입니다."));
        assertThat(client.session().getId()).isEqualTo(sessionBefore);
        assertThat(client.perform(get("/api/auth/me")).getResponse().getStatus()).isEqualTo(401);
        assertThat(repository.findByEmployeeNo("22222222").orElseThrow().lastLoginAt()).isNull();
    }

    @Test
    void 로그인_실패하면_인증되지_않는다() throws Exception {
        Client client = new Client(mvc);
        client.login("12345678", "wrong1234");

        assertThat(client.perform(get("/api/auth/me")).getResponse().getStatus()).isEqualTo(401);
    }

    @Test
    void 사번이_8자리_숫자가_아니면_400_VALIDATION_ERROR() throws Exception {
        for (String employeeNo : new String[] {"1234567", "123456789", "abcdefgh", ""}) {
            MockHttpServletResponse response = new Client(mvc).login(employeeNo, "user1234").getResponse();
            assertThat(response.getStatus()).as(employeeNo).isEqualTo(400);
            assertThat(json(response).get("code")).isEqualTo("VALIDATION_ERROR");
            assertThat(response.getContentAsString()).doesNotContain("user1234");
        }
    }

    @Test
    void 잘못된_JSON은_400_VALIDATION_ERROR() throws Exception {
        Client client = new Client(mvc);
        client.fetchCsrf();
        MockHttpServletResponse response = client.perform(post("/api/auth/login")
                .contentType(MediaType.APPLICATION_JSON).content("{not-json")).getResponse();

        assertThat(response.getStatus()).isEqualTo(400);
        assertThat(json(response).get("code")).isEqualTo("VALIDATION_ERROR");
    }

    // ---- me / 로그아웃 ----

    @Test
    void 로그인하지_않고_me를_부르면_401() throws Exception {
        MockHttpServletResponse response = mvc.perform(get("/api/auth/me")).andReturn().getResponse();

        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(json(response).get("code")).isEqualTo("UNAUTHENTICATED");
    }

    @Test
    void 로그아웃하면_204_이후_보호_API는_401() throws Exception {
        Client client = new Client(mvc);
        client.login("12345678", "user1234");

        MockHttpServletResponse logout = client.perform(post("/api/auth/logout")).getResponse();

        assertThat(logout.getStatus()).isEqualTo(204);
        assertThat(client.session().isInvalid()).isTrue();
        MockHttpServletResponse me = mvc.perform(get("/api/auth/me").session(client.session()))
                .andReturn().getResponse();
        assertThat(me.getStatus()).isEqualTo(401);
    }

    private static Map<String, Object> json(MvcResult result) throws Exception {
        return json(result.getResponse());
    }

    private static Map<String, Object> withoutTs(MockHttpServletResponse response) throws Exception {
        Map<String, Object> body = new java.util.HashMap<>(json(response));
        body.remove("ts");
        return body;
    }

    private static Map<String, Object> json(MockHttpServletResponse response) throws Exception {
        return JsonPath.read(response.getContentAsString(), "$");
    }

    private static void assertNoPasswordFields(MvcResult result) throws Exception {
        assertThat(result.getResponse().getContentAsString().toLowerCase())
                .doesNotContain("password").doesNotContain("hash").doesNotContain("$2a$");
    }
}
