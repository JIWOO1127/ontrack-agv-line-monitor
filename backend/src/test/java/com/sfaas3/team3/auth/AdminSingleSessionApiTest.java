package com.sfaas3.team3.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.jayway.jsonpath.JsonPath;
import com.sfaas3.team3.auth.domain.LoginUser;
import com.sfaas3.team3.support.ApiTestSupport;
import com.sfaas3.team3.support.ApiTestSupport.Client;
import com.sfaas3.team3.support.FakeUserRepositoryConfig;
import com.sfaas3.team3.user.domain.Role;
import com.sfaas3.team3.user.domain.User;
import com.sfaas3.team3.user.repository.InMemoryUserRepository;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.session.SessionRegistry;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.session.HttpSessionDestroyedEvent;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.context.WebApplicationContext;

/**
 * ADMIN 계정 하나에 활성 세션은 최대 1개. 이미 활성 세션이 있으면 다른 브라우저의 로그인은 409 ADMIN_ALREADY_LOGGED_IN.
 * Client 하나 = 브라우저 하나(독립 세션). 실제 Security 필터·세션·CSRF를 타고, DB만 메모리 Repository로 바꾼다.
 */
@SpringBootTest
@Import(FakeUserRepositoryConfig.class)
class AdminSingleSessionApiTest {

    static final String ADMIN_NO = "00000001";
    static final String ADMIN_PASSWORD = "admin1234";
    static final String USER_NO = "12345678";
    static final String USER_PASSWORD = "user1234";

    @Autowired
    WebApplicationContext context;

    @Autowired
    InMemoryUserRepository repository;

    @Autowired
    PasswordEncoder passwordEncoder;

    @Autowired
    SessionRegistry sessionRegistry;

    MockMvc mvc;
    User admin;
    ExecutorService executor;

    @BeforeEach
    void setUp() {
        mvc = ApiTestSupport.mockMvc(context);
        repository.clear();
        // 시퀀스가 계속 증가하므로 테스트마다 ADMIN id가 달라 다른 테스트의 세션과 섞이지 않는다.
        admin = repository.seed(ADMIN_NO, passwordEncoder.encode(ADMIN_PASSWORD), "관리자", Role.ADMIN, true);
        repository.seed(USER_NO, passwordEncoder.encode(USER_PASSWORD), "홍길동", Role.USER, true);
        executor = Executors.newFixedThreadPool(2);
    }

    @AfterEach
    void tearDown() {
        repository.clear();
        executor.shutdownNow();
    }

    @Test
    void A가_로그인한_동안_B는_409이고_A는_계속_쓰며_A가_로그아웃하면_B가_로그인된다() throws Exception {
        Client a = new Client(mvc);
        assertThat(a.login(ADMIN_NO, ADMIN_PASSWORD).getResponse().getStatus()).isEqualTo(200);

        Client b = new Client(mvc);
        MockHttpServletResponse rejected = b.login(ADMIN_NO, ADMIN_PASSWORD).getResponse();
        assertAlreadyLoggedIn(rejected);

        // A의 세션은 그대로: 관리자 API(+CSRF)가 된다.
        assertThat(createUser(a, "00012345").getStatus()).isEqualTo(201);
        assertThat(me(a).getStatus()).isEqualTo(200);
        // B에는 인증 세션이 없다.
        assertThat(me(b).getStatus()).isEqualTo(401);

        assertThat(a.perform(post("/api/auth/logout")).getResponse().getStatus()).isEqualTo(204);

        assertThat(b.login(ADMIN_NO, ADMIN_PASSWORD).getResponse().getStatus()).isEqualTo(200);
        assertThat(me(b).getStatus()).isEqualTo(200);
        assertThat(me(a).getStatus()).isEqualTo(401);
    }

    @Test
    void 거절된_로그인은_세션을_등록하지_않고_마지막_로그인_시간도_바꾸지_않는다() throws Exception {
        Client a = new Client(mvc);
        a.login(ADMIN_NO, ADMIN_PASSWORD);
        OffsetDateTime afterA = lastLoginAt();
        Client b = new Client(mvc);
        b.fetchCsrf();
        String bSessionBefore = b.session().getId();

        assertAlreadyLoggedIn(b.login(ADMIN_NO, ADMIN_PASSWORD).getResponse());

        assertThat(lastLoginAt()).isEqualTo(afterA);
        assertThat(adminSessionIds()).containsExactly(a.session().getId());
        assertThat(b.session().getId()).isEqualTo(bSessionBefore);
    }

    @Test
    void 틀린_비밀번호는_A가_로그인_중이어도_401_INVALID_CREDENTIALS() throws Exception {
        Client a = new Client(mvc);
        a.login(ADMIN_NO, ADMIN_PASSWORD);

        MockHttpServletResponse wrong = new Client(mvc).login(ADMIN_NO, "wrong1234").getResponse();

        assertThat(wrong.getStatus()).isEqualTo(401);
        assertThat(code(wrong)).isEqualTo("INVALID_CREDENTIALS");
        assertThat(me(a).getStatus()).isEqualTo(200);
    }

    @Test
    void 두_브라우저가_동시에_로그인하면_정확히_한쪽만_성공한다() throws Exception {
        for (int round = 0; round < 20; round++) {
            Client first = new Client(mvc);
            Client second = new Client(mvc);
            first.fetchCsrf();
            second.fetchCsrf();
            CountDownLatch start = new CountDownLatch(1);

            Future<MockHttpServletResponse> f1 = executor.submit(() -> {
                start.await();
                return first.login(ADMIN_NO, ADMIN_PASSWORD).getResponse();
            });
            Future<MockHttpServletResponse> f2 = executor.submit(() -> {
                start.await();
                return second.login(ADMIN_NO, ADMIN_PASSWORD).getResponse();
            });
            start.countDown();
            MockHttpServletResponse r1 = f1.get(10, TimeUnit.SECONDS);
            MockHttpServletResponse r2 = f2.get(10, TimeUnit.SECONDS);

            assertThat(List.of(r1.getStatus(), r2.getStatus())).as("round %d", round).containsExactlyInAnyOrder(200, 409);
            Client winner = r1.getStatus() == 200 ? first : second;
            Client loser = winner == first ? second : first;
            assertAlreadyLoggedIn(winner == first ? r2 : r1);
            assertThat(me(winner).getStatus()).isEqualTo(200);
            assertThat(me(loser).getStatus()).isEqualTo(401);
            assertThat(adminSessionIds()).containsExactly(winner.session().getId());

            assertThat(winner.perform(post("/api/auth/logout")).getResponse().getStatus()).isEqualTo(204);
        }
    }

    @Test
    void 서버에서_A의_세션이_만료되면_B가_로그인된다() throws Exception {
        Client a = new Client(mvc);
        a.login(ADMIN_NO, ADMIN_PASSWORD);
        Client b = new Client(mvc);
        assertAlreadyLoggedIn(b.login(ADMIN_NO, ADMIN_PASSWORD).getResponse());

        // 유휴 만료: 컨테이너가 세션을 없애고 HttpSessionEventPublisher가 이벤트를 낸다(MockMvc에는 없어 직접 낸다).
        MockHttpSession session = a.session();
        session.invalidate();
        context.publishEvent(new HttpSessionDestroyedEvent(session));

        assertThat(b.login(ADMIN_NO, ADMIN_PASSWORD).getResponse().getStatus()).isEqualTo(200);
        assertThat(me(b).getStatus()).isEqualTo(200);
    }

    @Test
    void 같은_세션에서_다시_로그인하면_중복으로_세지_않는다() throws Exception {
        Client a = new Client(mvc);
        assertThat(a.login(ADMIN_NO, ADMIN_PASSWORD).getResponse().getStatus()).isEqualTo(200);
        String firstId = a.session().getId();

        assertThat(a.login(ADMIN_NO, ADMIN_PASSWORD).getResponse().getStatus()).isEqualTo(200);

        // 세션 ID는 다시 바뀌고, 등록된 활성 세션은 새 ID 하나뿐이다.
        assertThat(a.session().getId()).isNotEqualTo(firstId);
        assertThat(adminSessionIds()).containsExactly(a.session().getId());
        assertThat(me(a).getStatus()).isEqualTo(200);

        Client b = new Client(mvc);
        assertAlreadyLoggedIn(b.login(ADMIN_NO, ADMIN_PASSWORD).getResponse());
        a.perform(post("/api/auth/logout"));
        assertThat(b.login(ADMIN_NO, ADMIN_PASSWORD).getResponse().getStatus()).isEqualTo(200);
    }

    @Test
    void USER는_여러_브라우저에서_동시에_로그인할_수_있다() throws Exception {
        Client u1 = new Client(mvc);
        Client u2 = new Client(mvc);

        assertThat(u1.login(USER_NO, USER_PASSWORD).getResponse().getStatus()).isEqualTo(200);
        assertThat(u2.login(USER_NO, USER_PASSWORD).getResponse().getStatus()).isEqualTo(200);

        assertThat(me(u1).getStatus()).isEqualTo(200);
        assertThat(me(u2).getStatus()).isEqualTo(200);
    }

    // ---- 도구 ----

    MockHttpServletResponse me(Client client) throws Exception {
        return client.perform(get("/api/auth/me")).getResponse();
    }

    MockHttpServletResponse createUser(Client client, String employeeNo) throws Exception {
        return client.perform(post("/api/admin/users").contentType(MediaType.APPLICATION_JSON)
                .content("{\"employeeNo\":\"" + employeeNo + "\",\"name\":\"신규\",\"password\":\"user5678\"}"))
                .getResponse();
    }

    OffsetDateTime lastLoginAt() {
        return repository.findByEmployeeNo(ADMIN_NO).orElseThrow().lastLoginAt();
    }

    /** SessionRegistry에 남은 이 ADMIN의 활성(만료 표시 안 된) 세션 ID. */
    List<String> adminSessionIds() {
        return sessionRegistry.getAllPrincipals().stream()
                .filter(p -> p instanceof LoginUser u && u.id() == admin.id())
                .flatMap(p -> sessionRegistry.getAllSessions(p, false).stream())
                .map(s -> s.getSessionId())
                .toList();
    }

    static void assertAlreadyLoggedIn(MockHttpServletResponse response) throws Exception {
        assertThat(response.getStatus()).isEqualTo(409);
        assertThat(code(response)).isEqualTo("ADMIN_ALREADY_LOGGED_IN");
        assertThat(JsonPath.<String>read(response.getContentAsString(), "$.message"))
                .isEqualTo("이미 다른 브라우저에서 로그인 중입니다. 기존 브라우저에서 로그아웃한 뒤 다시 시도해 주세요.");
    }

    static String code(MockHttpServletResponse response) throws Exception {
        return JsonPath.read(response.getContentAsString(), "$.code");
    }
}
