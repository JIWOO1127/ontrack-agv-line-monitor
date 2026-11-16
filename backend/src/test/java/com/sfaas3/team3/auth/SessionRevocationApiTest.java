package com.sfaas3.team3.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;

import com.jayway.jsonpath.JsonPath;
import com.sfaas3.team3.common.exception.BusinessException;
import com.sfaas3.team3.support.ApiTestSupport;
import com.sfaas3.team3.support.ApiTestSupport.Client;
import com.sfaas3.team3.support.FakeUserRepositoryConfig;
import com.sfaas3.team3.user.domain.Role;
import com.sfaas3.team3.user.domain.User;
import com.sfaas3.team3.user.repository.InMemoryUserRepository;
import com.sfaas3.team3.user.service.UserService;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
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
import org.springframework.security.web.session.HttpSessionDestroyedEvent;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;

/**
 * 관리자가 USER를 비활성화하면 그 사용자의 기존 세션이 즉시 끊기는지 확인한다.
 * 실제 Security 필터·세션·CSRF를 타고, DB만 메모리 Repository로 바꾼다.
 * Client 하나 = 브라우저 하나(세션 하나). 같은 브라우저의 여러 탭은 같은 세션을 쓴다.
 */
@SpringBootTest
@Import(FakeUserRepositoryConfig.class)
class SessionRevocationApiTest {

    static final String ADMIN_NO = "00000001";
    static final String A_NO = "12345678";
    static final String B_NO = "87654321";
    static final String PASSWORD = "user1234";

    @Autowired
    WebApplicationContext context;

    @Autowired
    InMemoryUserRepository repository;

    @Autowired
    PasswordEncoder passwordEncoder;

    @Autowired
    UserService userService;

    @Autowired
    PlatformTransactionManager transactionManager;

    MockMvc mvc;
    User admin;
    User userA;
    Client adminClient;
    ExecutorService executor;

    @BeforeEach
    void setUp() throws Exception {
        mvc = ApiTestSupport.mockMvc(context);
        repository.clear();
        admin = repository.seed(ADMIN_NO, passwordEncoder.encode("admin1234"), "관리자", Role.ADMIN, true);
        userA = repository.seed(A_NO, passwordEncoder.encode(PASSWORD), "사용자A", Role.USER, true);
        repository.seed(B_NO, passwordEncoder.encode(PASSWORD), "사용자B", Role.USER, true);
        adminClient = loggedIn(ADMIN_NO, "admin1234");
        executor = Executors.newFixedThreadPool(4);
    }

    @AfterEach
    void tearDown() {
        repository.clear();
        executor.shutdownNow();
    }

    // ---- 기존 세션 회수 ----

    @Test
    void 비활성화하면_A의_두_세션_모두_me가_401_UNAUTHORIZED() throws Exception {
        Client a1 = loggedIn(A_NO, PASSWORD);
        Client a2 = loggedIn(A_NO, PASSWORD);
        assertThat(me(a1).getStatus()).isEqualTo(200);
        assertThat(me(a2).getStatus()).isEqualTo(200);

        assertThat(changeActive(A_NO, false).getStatus()).isEqualTo(200);

        assertUnauthorized(me(a1));
        assertUnauthorized(me(a2));
    }

    @Test
    void 비활성화된_세션은_다른_보호_API도_401() throws Exception {
        Client a = loggedIn(A_NO, PASSWORD);

        changeActive(A_NO, false);

        assertUnauthorized(a.perform(get("/api/auth/events").accept(MediaType.TEXT_EVENT_STREAM)).getResponse());
        assertUnauthorized(a.perform(get("/api/does-not-exist")).getResponse());
    }

    @Test
    void B와_관리자_세션은_그대로이고_A의_새_로그인은_401_ACCOUNT_DEACTIVATED() throws Exception {
        Client a = loggedIn(A_NO, PASSWORD);
        Client b = loggedIn(B_NO, PASSWORD);

        changeActive(A_NO, false);

        assertUnauthorized(me(a));
        assertThat(me(b).getStatus()).isEqualTo(200);
        assertThat(JsonPath.<String>read(me(b).getContentAsString(), "$.employeeNo")).isEqualTo(B_NO);
        assertThat(me(adminClient).getStatus()).isEqualTo(200);
        // 관리자는 다른 작업을 계속할 수 있다(CSRF 토큰도 그대로 유효).
        assertThat(changeActive(B_NO, true).getStatus()).isEqualTo(200);

        MockHttpServletResponse relogin = new Client(mvc).login(A_NO, PASSWORD).getResponse();
        assertThat(relogin.getStatus()).isEqualTo(401);
        assertThat(code(relogin)).isEqualTo("ACCOUNT_DEACTIVATED");
    }

    @Test
    void 재활성화해도_기존_세션은_401이고_새_로그인만_성공한다() throws Exception {
        Client oldSession = loggedIn(A_NO, PASSWORD);

        changeActive(A_NO, false);
        // 비활성화 뒤 아무 요청도 하지 않은 채 재활성화한다(기존 쿠키가 살아나면 안 된다).
        assertThat(changeActive(A_NO, true).getStatus()).isEqualTo(200);

        assertUnauthorized(me(oldSession));
        Client fresh = new Client(mvc);
        assertThat(fresh.login(A_NO, PASSWORD).getResponse().getStatus()).isEqualTo(200);
        assertThat(me(fresh).getStatus()).isEqualTo(200);
    }

    @Test
    void 같은_계정을_두_번_비활성화해도_200이고_세션은_계속_401() throws Exception {
        Client a = loggedIn(A_NO, PASSWORD);

        assertThat(changeActive(A_NO, false).getStatus()).isEqualTo(200);
        assertThat(changeActive(A_NO, false).getStatus()).isEqualTo(200);

        assertUnauthorized(me(a));
    }

    @Test
    void 활성화_요청은_세션을_회수하지_않는다() throws Exception {
        Client a = loggedIn(A_NO, PASSWORD);

        assertThat(changeActive(A_NO, true).getStatus()).isEqualTo(200);

        assertThat(me(a).getStatus()).isEqualTo(200);
    }

    // ---- 실패·롤백이면 세션 유지 ----

    @Test
    void 비활성화가_실패하면_세션은_그대로다() throws Exception {
        Client a = loggedIn(A_NO, PASSWORD);

        assertThat(changeActive("99999999", false).getStatus()).isEqualTo(404);
        assertThat(changeActive(ADMIN_NO, false).getStatus()).isEqualTo(403);

        assertThat(me(a).getStatus()).isEqualTo(200);
        assertThat(me(adminClient).getStatus()).isEqualTo(200);
    }

    @Test
    void 비활성화_트랜잭션이_롤백되면_세션을_회수하지_않는다() throws Exception {
        Client a = loggedIn(A_NO, PASSWORD);
        TransactionTemplate tx = new TransactionTemplate(transactionManager);

        tx.executeWithoutResult(status -> {
            userService.changeActive(admin.id(), A_NO, false);
            status.setRollbackOnly();
        });
        assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
            userService.changeActive(admin.id(), A_NO, false);
            throw new IllegalStateException("커밋 전에 실패");
        })).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> userService.changeActive(admin.id(), "99999999", false))
                .isInstanceOf(BusinessException.class);

        assertThat(me(a).getStatus()).isEqualTo(200);
    }

    // ---- 로그인과 비활성화가 겹칠 때 ----

    @Test
    void 로그인이_활성_확인을_통과한_직후_비활성화가_커밋되면_로그인은_실패하고_세션도_남지_않는다() throws Exception {
        // 로그인 처리 중(활성 확인 뒤, 세션 저장 전)에 다른 스레드의 비활성화가 끝까지 커밋된다.
        repository.onLastLoginUpdated(id -> {
            if (id == userA.id()) {
                runInOtherThread(() -> userService.changeActive(admin.id(), A_NO, false));
            }
        });
        Client racing = new Client(mvc);

        MockHttpServletResponse login = racing.login(A_NO, PASSWORD).getResponse();

        assertThat(login.getStatus()).isEqualTo(401);
        // 비밀번호는 맞았고 그사이 비활성화가 확정됐으므로 계정 상태를 알려 준다(세션은 버린다).
        assertThat(code(login)).isEqualTo("ACCOUNT_DEACTIVATED");
        assertUnauthorized(me(racing));
    }

    @Test
    void 로그인과_비활성화를_동시에_여러_번_실행해도_비활성_계정에_쓸_수_있는_세션이_남지_않는다() throws Exception {
        for (int round = 0; round < 20; round++) {
            assertThat(changeActive(A_NO, true).getStatus()).isEqualTo(200);
            Client racing = new Client(mvc);
            racing.fetchCsrf();
            CountDownLatch start = new CountDownLatch(1);

            Future<Integer> login = executor.submit(() -> {
                start.await();
                return racing.login(A_NO, PASSWORD).getResponse().getStatus();
            });
            Future<Integer> deactivate = executor.submit(() -> {
                start.await();
                return changeActive(A_NO, false).getStatus();
            });
            start.countDown();

            assertThat(login.get(10, TimeUnit.SECONDS)).isIn(200, 401);
            assertThat(deactivate.get(10, TimeUnit.SECONDS)).isEqualTo(200);
            assertThat(me(racing).getStatus()).as("round %d", round).isEqualTo(401);
        }
    }

    // ---- 실시간 통지(SSE) ----

    @Test
    void 열려_있는_A의_이벤트_스트림은_비활성화_통지를_받고_닫힌다_B와_관리자는_받지_않는다() throws Exception {
        Client a1 = loggedIn(A_NO, PASSWORD);
        Client a2 = loggedIn(A_NO, PASSWORD);
        Client b = loggedIn(B_NO, PASSWORD);
        List<MvcResult> aStreams = new ArrayList<>(List.of(openEvents(a1), openEvents(a1), openEvents(a2)));
        MvcResult bStream = openEvents(b);
        MvcResult adminStream = openEvents(adminClient);

        changeActive(A_NO, false);

        for (MvcResult stream : aStreams) {
            assertThat(stream.getResponse().getContentAsString()).contains("event:session-revoked");
        }
        assertThat(bStream.getResponse().getContentAsString()).doesNotContain("session-revoked");
        assertThat(adminStream.getResponse().getContentAsString()).doesNotContain("session-revoked");
    }

    @Test
    void 세션이_끝나면_스트림은_session_ended를_받고_비동기_마무리도_오류_없이_끝난다() throws Exception {
        Client a = loggedIn(A_NO, PASSWORD);
        MvcResult stream = openEvents(a);
        MockHttpSession session = a.session();

        // 유휴 만료·로그아웃: 컨테이너가 세션을 없애고 HttpSessionEventPublisher가 이벤트를 낸다(MockMvc에는 없어 직접 낸다).
        session.invalidate();
        context.publishEvent(new HttpSessionDestroyedEvent(session));

        assertThat(stream.getResponse().getContentAsString()).contains("event:session-ended");
        // 스트림이 끝난 뒤의 비동기 디스패치: 세션이 없어도 인가 거부 예외 없이 끝나야 한다.
        MvcResult dispatched = mvc.perform(asyncDispatch(stream)).andReturn();
        assertThat(dispatched.getResolvedException()).isNull();
        assertThat(dispatched.getResponse().getStatus()).isEqualTo(200);
    }

    @Test
    void 이벤트_스트림은_로그인해야_열리고_응답_형식은_text_event_stream() throws Exception {
        assertUnauthorized(new Client(mvc).perform(get("/api/auth/events")
                .accept(MediaType.TEXT_EVENT_STREAM)).getResponse());

        MvcResult stream = openEvents(loggedIn(A_NO, PASSWORD));
        assertThat(stream.getResponse().getContentType()).startsWith(MediaType.TEXT_EVENT_STREAM_VALUE);
    }

    // ---- 도구 ----

    Client loggedIn(String employeeNo, String password) throws Exception {
        Client client = new Client(mvc);
        assertThat(client.login(employeeNo, password).getResponse().getStatus()).isEqualTo(200);
        return client;
    }

    MockHttpServletResponse me(Client client) throws Exception {
        return client.perform(get("/api/auth/me")).getResponse();
    }

    MvcResult openEvents(Client client) throws Exception {
        MvcResult result = client.perform(get("/api/auth/events").accept(MediaType.TEXT_EVENT_STREAM));
        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        assertThat(result.getRequest().isAsyncStarted()).isTrue();
        return result;
    }

    MockHttpServletResponse changeActive(String employeeNo, boolean active) throws Exception {
        synchronized (adminClient) {
            return adminClient.perform(patch("/api/admin/users/" + employeeNo + "/active")
                    .contentType(MediaType.APPLICATION_JSON).content("{\"active\":" + active + "}")).getResponse();
        }
    }

    void runInOtherThread(Runnable task) {
        try {
            CompletableFuture.runAsync(task, executor).get(10, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static void assertUnauthorized(MockHttpServletResponse response) throws Exception {
        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(code(response)).isEqualTo("UNAUTHORIZED");
    }

    static String code(MockHttpServletResponse response) throws Exception {
        return JsonPath.read(response.getContentAsString(), "$.code");
    }
}
