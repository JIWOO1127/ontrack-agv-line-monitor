package com.sfaas3.team3.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.jayway.jsonpath.JsonPath;
import com.sfaas3.team3.support.ApiTestSupport;
import com.sfaas3.team3.support.ApiTestSupport.Client;
import com.sfaas3.team3.support.FakeUserRepositoryConfig;
import com.sfaas3.team3.user.domain.Role;
import com.sfaas3.team3.user.domain.User;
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
import org.springframework.web.context.WebApplicationContext;

/** /api/admin/users API 테스트. 실제 Security 필터·세션·CSRF를 타고, DB만 메모리 Repository로 바꾼다. */
@SpringBootTest
@Import(FakeUserRepositoryConfig.class)
class AdminUserApiTest {

    @Autowired
    WebApplicationContext context;

    @Autowired
    InMemoryUserRepository repository;

    @Autowired
    PasswordEncoder passwordEncoder;

    MockMvc mvc;
    User admin;
    Client adminClient;

    @BeforeEach
    void setUp() throws Exception {
        mvc = ApiTestSupport.mockMvc(context);
        repository.clear();
        admin = repository.seed("00000001", passwordEncoder.encode("admin1234"), "관리자", Role.ADMIN, true);
        repository.seed("12345678", passwordEncoder.encode("user1234"), "홍길동", Role.USER, true);
        adminClient = new Client(mvc);
        adminClient.login("00000001", "admin1234");
    }

    // ---- 계정 발급 ----

    @Test
    void ADMIN이_일반_사용자를_만들면_201_역할은_USER_createdBy는_ADMIN_id() throws Exception {
        MockHttpServletResponse response = createUser(adminClient, "{\"employeeNo\":\"00012345\","
                + "\"name\":\"김영\",\"password\":\"user5678\"}");

        assertThat(response.getStatus()).isEqualTo(201);
        assertThat(json(response)).containsExactlyInAnyOrderEntriesOf(
                Map.of("employeeNo", "00012345", "name", "김영", "role", "USER", "active", true));
        assertNoPasswordOrInternalFields(response);

        User stored = repository.findByEmployeeNo("00012345").orElseThrow();
        assertThat(stored.createdBy()).isEqualTo(admin.id());
        assertThat(stored.passwordHash()).isNotEqualTo("user5678");
        assertThat(passwordEncoder.matches("user5678", stored.passwordHash())).isTrue();
        // 만든 계정으로 로그인할 수 있다.
        assertThat(new Client(mvc).login("00012345", "user5678").getResponse().getStatus()).isEqualTo(200);
    }

    @Test
    void 요청에_role_ADMIN을_넣어도_항상_USER로_만들어진다() throws Exception {
        MockHttpServletResponse response = createUser(adminClient, "{\"employeeNo\":\"33333333\","
                + "\"name\":\"침입\",\"password\":\"user5678\",\"role\":\"ADMIN\"}");

        assertThat(response.getStatus()).isEqualTo(201);
        assertThat(json(response).get("role")).isEqualTo("USER");
        assertThat(repository.findByEmployeeNo("33333333").orElseThrow().role()).isEqualTo(Role.USER);
        assertThat(repository.countByRole(Role.ADMIN)).isEqualTo(1);
    }

    @Test
    void 같은_사번을_다시_요청하면_409_USER_ALREADY_EXISTS_계정은_하나() throws Exception {
        String body = "{\"employeeNo\":\"44444444\",\"name\":\"이순신\",\"password\":\"user5678\"}";
        assertThat(createUser(adminClient, body).getStatus()).isEqualTo(201);

        MockHttpServletResponse second = createUser(adminClient,
                "{\"employeeNo\":\"44444444\",\"name\":\"다른이름\",\"password\":\"other999\"}");

        assertThat(second.getStatus()).isEqualTo(409);
        assertThat(json(second).get("code")).isEqualTo("USER_ALREADY_EXISTS");
        assertThat(repository.all()).filteredOn(u -> u.employeeNo().equals("44444444")).hasSize(1);
        assertThat(repository.findByEmployeeNo("44444444").orElseThrow().name()).isEqualTo("이순신");
    }

    @Test
    void 비밀번호가_영문_숫자_조건을_만족하지_않으면_400_저장_안_됨() throws Exception {
        for (String password : new String[] {"onlyletters", "12345678", ""}) {
            MockHttpServletResponse response = createUser(adminClient,
                    "{\"employeeNo\":\"55555555\",\"name\":\"홍\",\"password\":\"" + password + "\"}");
            assertThat(response.getStatus()).as(password).isEqualTo(400);
            assertThat(json(response).get("code")).isEqualTo("VALIDATION_ERROR");
            if (!password.isEmpty()) {
                assertThat(response.getContentAsString()).doesNotContain(password);
            }
        }
        assertThat(repository.findByEmployeeNo("55555555")).isEmpty();
    }

    @Test
    void 사번_형식이나_이름이_틀리면_400() throws Exception {
        assertThat(createUser(adminClient, "{\"employeeNo\":\"1234\",\"name\":\"홍\",\"password\":\"user5678\"}")
                .getStatus()).isEqualTo(400);
        assertThat(createUser(adminClient, "{\"employeeNo\":\"55555555\",\"name\":\" \",\"password\":\"user5678\"}")
                .getStatus()).isEqualTo(400);
        assertThat(repository.findByEmployeeNo("55555555")).isEmpty();
    }

    @Test
    void USER가_admin_API를_부르면_403_FORBIDDEN() throws Exception {
        Client user = new Client(mvc);
        user.login("12345678", "user1234");

        MockHttpServletResponse create = createUser(user,
                "{\"employeeNo\":\"66666666\",\"name\":\"홍\",\"password\":\"user5678\"}");
        MockHttpServletResponse deactivate = changeActive(user, "12345678", false);

        assertThat(create.getStatus()).isEqualTo(403);
        assertThat(json(create).get("code")).isEqualTo("FORBIDDEN");
        assertThat(deactivate.getStatus()).isEqualTo(403);
        assertThat(repository.findByEmployeeNo("66666666")).isEmpty();
        assertThat(repository.findByEmployeeNo("12345678").orElseThrow().active()).isTrue();
    }

    @Test
    void 로그인하지_않고_admin_API를_부르면_401() throws Exception {
        Client anonymous = new Client(mvc);
        anonymous.fetchCsrf();

        MockHttpServletResponse response = createUser(anonymous,
                "{\"employeeNo\":\"66666666\",\"name\":\"홍\",\"password\":\"user5678\"}");

        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(json(response).get("code")).isEqualTo("UNAUTHORIZED");
    }

    @Test
    void CSRF_토큰_없는_계정_발급은_403() throws Exception {
        MockHttpServletResponse response = adminClient.performWithoutCsrf(post("/api/admin/users")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"employeeNo\":\"66666666\",\"name\":\"홍\",\"password\":\"user5678\"}")).getResponse();

        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(repository.findByEmployeeNo("66666666")).isEmpty();
    }

    // ---- 활성화 상태 ----

    @Test
    void USER_비활성화_성공_이후_그_사용자는_로그인할_수_없다() throws Exception {
        MockHttpServletResponse response = changeActive(adminClient, "12345678", false);

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(json(response)).containsExactlyInAnyOrderEntriesOf(
                Map.of("employeeNo", "12345678", "name", "홍길동", "role", "USER", "active", false));
        assertNoPasswordOrInternalFields(response);
        assertThat(repository.findByEmployeeNo("12345678").orElseThrow().updatedBy()).isEqualTo(admin.id());

        MockHttpServletResponse login = new Client(mvc).login("12345678", "user1234").getResponse();
        assertThat(login.getStatus()).isEqualTo(401);
        assertThat(json(login).get("code")).isEqualTo("ACCOUNT_DEACTIVATED");
        // 비밀번호가 틀리면 비활성 계정이어도 계정 상태를 알려 주지 않는다.
        MockHttpServletResponse wrong = new Client(mvc).login("12345678", "wrong1234").getResponse();
        assertThat(json(wrong).get("code")).isEqualTo("INVALID_CREDENTIALS");

        // 다시 활성화하면 로그인된다.
        assertThat(changeActive(adminClient, "12345678", true).getStatus()).isEqualTo(200);
        assertThat(new Client(mvc).login("12345678", "user1234").getResponse().getStatus()).isEqualTo(200);
    }

    @Test
    void ADMIN_비활성화_시도는_403_ADMIN_OPERATION_NOT_ALLOWED() throws Exception {
        MockHttpServletResponse response = changeActive(adminClient, "00000001", false);

        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(json(response).get("code")).isEqualTo("ADMIN_OPERATION_NOT_ALLOWED");
        assertThat(repository.findByEmployeeNo("00000001").orElseThrow().active()).isTrue();
    }

    @Test
    void 없는_사번은_404_USER_NOT_FOUND() throws Exception {
        MockHttpServletResponse response = changeActive(adminClient, "99999999", false);

        assertThat(response.getStatus()).isEqualTo(404);
        assertThat(json(response).get("code")).isEqualTo("USER_NOT_FOUND");
    }

    @Test
    void 경로의_사번_형식이_틀리거나_active가_없으면_400() throws Exception {
        assertThat(changeActive(adminClient, "1234", false).getStatus()).isEqualTo(400);

        MockHttpServletResponse noActive = adminClient.perform(patch("/api/admin/users/12345678/active")
                .contentType(MediaType.APPLICATION_JSON).content("{}")).getResponse();
        assertThat(noActive.getStatus()).isEqualTo(400);
        assertThat(json(noActive).get("code")).isEqualTo("VALIDATION_ERROR");
    }

    private static MockHttpServletResponse createUser(Client client, String body) throws Exception {
        return client.perform(post("/api/admin/users").contentType(MediaType.APPLICATION_JSON).content(body))
                .getResponse();
    }

    private static MockHttpServletResponse changeActive(Client client, String employeeNo, boolean active)
            throws Exception {
        return client.perform(patch("/api/admin/users/" + employeeNo + "/active")
                .contentType(MediaType.APPLICATION_JSON).content("{\"active\":" + active + "}")).getResponse();
    }

    private static Map<String, Object> json(MockHttpServletResponse response) throws Exception {
        return JsonPath.read(response.getContentAsString(), "$");
    }

    private static void assertNoPasswordOrInternalFields(MockHttpServletResponse response) throws Exception {
        assertThat(json(response)).doesNotContainKeys("id", "password", "passwordHash", "createdBy", "updatedBy");
        assertThat(response.getContentAsString().toLowerCase()).doesNotContain("password").doesNotContain("$2a$");
    }
}
