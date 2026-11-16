package com.sfaas3.team3.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.jayway.jsonpath.JsonPath;
import com.sfaas3.team3.support.ApiTestSupport;
import com.sfaas3.team3.support.ApiTestSupport.Client;
import com.sfaas3.team3.user.service.AdminBootstrapService;
import com.sfaas3.team3.user.service.UserService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.FileSystemResource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.session.SessionRegistry;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;

/**
 * 실제 PostgreSQL로 users 스키마 변경안(docs/design/users-schema.sql) + JdbcUserRepository + 세션 로그인 흐름을 확인한다.
 *
 * <p>T3_IT_DB_URL 환경 변수가 있을 때만 실행한다(평소 ./gradlew test에서는 건너뜀).
 * 일회용 PostgreSQL에만 쓴다. 실행할 때마다 새 schema(it_...)를 만들어 그 안에서만 테이블을 만들고, 끝나면 schema를 지운다.
 * 프로젝트 DB 포트(5433)를 가리키면 실행을 거부한다(AGENTS.md §10: 프로젝트 DB에 승인 없이 DDL 금지).
 *
 * <pre>
 * T3_IT_DB_URL=jdbc:postgresql://localhost:15432/it  T3_IT_DB_USER=it  T3_IT_DB_PASSWORD=...  ./gradlew test --tests '*UserPostgresIntegrationTest'
 * </pre>
 */
@SpringBootTest
@EnabledIfEnvironmentVariable(named = "T3_IT_DB_URL", matches = ".+")
class UserPostgresIntegrationTest {

    static final String ADMIN_NO = "00000001";
    static final String ADMIN_PASSWORD = "admin1234";
    static final String SCHEMA = "it_" + Long.toString(System.nanoTime(), 36);

    static String baseUrl() {
        String url = System.getenv("T3_IT_DB_URL");
        if (url.contains(":5433/")) {
            throw new IllegalStateException("T3_IT_DB_URL이 프로젝트 DB 포트(5433)를 가리킨다. 일회용 PostgreSQL을 쓴다.");
        }
        return url;
    }

    static Connection connect() throws SQLException {
        return DriverManager.getConnection(baseUrl(), System.getenv("T3_IT_DB_USER"), System.getenv("T3_IT_DB_PASSWORD"));
    }

    /** 스프링 컨텍스트(와 최초 ADMIN 등록)가 뜨기 전에 별도 schema에 스키마 변경안을 실행한다. */
    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) throws Exception {
        Path sql = Path.of(System.getenv().getOrDefault("T3_IT_SCHEMA_SQL", "../docs/design/users-schema.sql"));
        if (!Files.exists(sql)) {
            throw new IllegalStateException("스키마 변경안 파일 없음: " + sql.toAbsolutePath());
        }
        try (Connection c = connect(); Statement s = c.createStatement()) {
            s.execute("CREATE SCHEMA " + SCHEMA);
            s.execute("SET search_path TO " + SCHEMA);
            ScriptUtils.executeSqlScript(c, new FileSystemResource(sql));
        }
        String sep = baseUrl().contains("?") ? "&" : "?";
        registry.add("spring.datasource.url", () -> baseUrl() + sep + "currentSchema=" + SCHEMA);
        registry.add("spring.datasource.username", () -> System.getenv("T3_IT_DB_USER"));
        registry.add("spring.datasource.password", () -> System.getenv("T3_IT_DB_PASSWORD"));
        // 최초 ADMIN 등록(AdminBootstrapRunner)도 실제 DB로 확인한다
        registry.add("BOOTSTRAP_ADMIN_EMPLOYEE_NO", () -> ADMIN_NO);
        registry.add("BOOTSTRAP_ADMIN_NAME", () -> "관리자");
        registry.add("BOOTSTRAP_ADMIN_PASSWORD", () -> ADMIN_PASSWORD);
    }

    @AfterAll
    static void dropSchema() throws SQLException {
        try (Connection c = connect(); Statement s = c.createStatement()) {
            s.execute("DROP SCHEMA IF EXISTS " + SCHEMA + " CASCADE");
        }
    }

    @Autowired
    WebApplicationContext context;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    PasswordEncoder passwordEncoder;

    @Autowired
    AdminBootstrapService bootstrapService;

    @Autowired
    UserService userService;

    @Autowired
    PlatformTransactionManager transactionManager;

    @Autowired
    SessionRegistry sessionRegistry;

    /**
     * 테스트마다 브라우저를 새로 띄운 것처럼 세션 목록을 비운다. 같은 ADMIN(고정 id)이 여러 테스트에서 로그인하는데,
     * MockMvc에는 세션 종료 이벤트가 없어 앞 테스트의 세션이 목록에 남으면 ADMIN 1세션 제한(409)에 걸린다.
     */
    @BeforeEach
    void forgetSessionsOfPreviousTests() {
        for (Object principal : sessionRegistry.getAllPrincipals()) {
            sessionRegistry.getAllSessions(principal, true)
                    .forEach(session -> sessionRegistry.removeSessionInformation(session.getSessionId()));
        }
    }

    Client client() {
        MockMvc mvc = ApiTestSupport.mockMvc(context);
        return new Client(mvc);
    }

    Map<String, Object> row(String employeeNo) {
        return jdbc.queryForMap("SELECT * FROM users WHERE employee_no = ?", employeeNo);
    }

    Client adminLoggedIn() throws Exception {
        Client admin = client();
        assertThat(admin.login(ADMIN_NO, ADMIN_PASSWORD).getResponse().getStatus()).isEqualTo(200);
        return admin;
    }

    MockHttpServletResponse createUser(Client admin, String employeeNo, String name, String password) throws Exception {
        return admin.perform(post("/api/users").contentType(MediaType.APPLICATION_JSON)
                .content("{\"employee_no\":\"" + employeeNo + "\",\"name\":\"" + name + "\",\"password\":\"" + password + "\"}"))
                .getResponse();
    }

    MockHttpServletResponse setActive(Client admin, String employeeNo, boolean active) throws Exception {
        return admin.perform(patch("/api/users/" + employeeNo).contentType(MediaType.APPLICATION_JSON)
                .content("{\"active\":" + active + "}")).getResponse();
    }

    @Test
    void 테스트는_별도_schema에서만_돈다() {
        assertThat(jdbc.queryForObject("SELECT current_schema()", String.class)).isEqualTo(SCHEMA);
    }

    @Test
    void 환경변수로_최초_ADMIN이_한_명_BCrypt_해시로_등록되고_다시_실행해도_바뀌지_않는다() {
        Map<String, Object> admin = row(ADMIN_NO);
        assertThat(admin.get("role")).isEqualTo("ADMIN");
        assertThat(admin.get("active")).isEqualTo(true);
        assertThat(admin.get("created_by")).isNull();
        String hash = (String) admin.get("password_hash");
        assertThat(hash).startsWith("$2").doesNotContain(ADMIN_PASSWORD);
        assertThat(passwordEncoder.matches(ADMIN_PASSWORD, hash)).isTrue();

        // 재시작을 흉내: 다른 비밀번호로 다시 bootstrap → 아무것도 바꾸지 않는다
        assertThat(bootstrapService.bootstrap("00000002", "다른관리자", "other9999"))
                .isEqualTo(AdminBootstrapService.Result.ALREADY_EXISTS);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM users WHERE role = 'ADMIN'", Long.class)).isEqualTo(1);
        assertThat(row(ADMIN_NO).get("password_hash")).isEqualTo(hash);
    }

    @Test
    void ADMIN_로그인은_세션을_만들고_last_login_at을_기록한다() throws Exception {
        Client admin = adminLoggedIn();
        assertThat(row(ADMIN_NO).get("last_login_at")).isNotNull();
        MockHttpServletResponse me = admin.perform(get("/api/auth/me")).getResponse();
        assertThat(me.getStatus()).isEqualTo(200);
        assertThat((String) JsonPath.read(me.getContentAsString(), "$.role")).isEqualTo("ADMIN");
        assertThat(me.getContentAsString()).doesNotContain("password").doesNotContain("\"id\"");
    }

    @Test
    void 틀린_비밀번호와_없는_사번은_같은_401() throws Exception {
        MockHttpServletResponse wrong = client().login(ADMIN_NO, "wrong1234").getResponse();
        MockHttpServletResponse unknown = client().login("99999999", "wrong1234").getResponse();
        assertThat(wrong.getStatus()).isEqualTo(401);
        assertThat(unknown.getStatus()).isEqualTo(401);
        // 응답 시각(ts)만 다르고 나머지는 같다.
        assertThat(wrong.getContentAsString().replaceAll("\"ts\":\"[^\"]*\"", ""))
                .isEqualTo(unknown.getContentAsString().replaceAll("\"ts\":\"[^\"]*\"", ""))
                .contains("INVALID_CREDENTIALS");
    }

    @Test
    void ADMIN이_USER를_발급하면_DB에_USER_활성_BCrypt로_저장되고_중복은_409() throws Exception {
        Client admin = adminLoggedIn();
        MockHttpServletResponse created = createUser(admin, "00012345", "홍길동", "user1234");
        assertThat(created.getStatus()).isEqualTo(201);

        Map<String, Object> user = row("00012345");
        long adminId = (Long) row(ADMIN_NO).get("id");
        assertThat(user.get("role")).isEqualTo("OPERATOR");
        assertThat(user.get("active")).isEqualTo(true);
        assertThat(user.get("name")).isEqualTo("홍길동");
        assertThat(user.get("created_by")).isEqualTo(adminId);
        assertThat((String) user.get("password_hash")).startsWith("$2").isNotEqualTo("user1234");

        MockHttpServletResponse dup = createUser(admin, "00012345", "다른이름", "other9999");
        assertThat(dup.getStatus()).isEqualTo(409);
        assertThat(dup.getContentAsString()).contains("USER_ALREADY_EXISTS");
        assertThat(row("00012345").get("name")).isEqualTo("홍길동");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM users WHERE employee_no = '00012345'", Long.class)).isEqualTo(1);
    }

    @Test
    void 비활성_USER는_로그인할_수_없고_다시_활성화하면_로그인된다() throws Exception {
        Client admin = adminLoggedIn();
        assertThat(createUser(admin, "00020001", "김작업", "user1234").getStatus()).isEqualTo(201);
        assertThat(client().login("00020001", "user1234").getResponse().getStatus()).isEqualTo(200);

        MockHttpServletResponse off = setActive(admin, "00020001", false);
        assertThat(off.getStatus()).isEqualTo(200);
        assertThat(row("00020001").get("active")).isEqualTo(false);
        assertThat(row("00020001").get("updated_by")).isEqualTo(row(ADMIN_NO).get("id"));
        MockHttpServletResponse denied = client().login("00020001", "user1234").getResponse();
        assertThat(denied.getStatus()).isEqualTo(401);
        assertThat(denied.getContentAsString()).contains("ACCOUNT_DEACTIVATED");
        assertThat(client().login("00020001", "wrong1234").getResponse().getContentAsString())
                .contains("INVALID_CREDENTIALS");

        assertThat(setActive(admin, "00020001", true).getStatus()).isEqualTo(200);
        assertThat(client().login("00020001", "user1234").getResponse().getStatus()).isEqualTo(200);
    }

    @Test
    void USER는_관리자_API를_쓸_수_없고_ADMIN_비활성화는_403_없는_사번은_404() throws Exception {
        Client admin = adminLoggedIn();
        assertThat(createUser(admin, "00030001", "이사용", "user1234").getStatus()).isEqualTo(201);
        Client user = client();
        assertThat(user.login("00030001", "user1234").getResponse().getStatus()).isEqualTo(200);
        assertThat(createUser(user, "00030002", "박", "user1234").getStatus()).isEqualTo(403);

        MockHttpServletResponse adminOff = setActive(admin, ADMIN_NO, false);
        assertThat(adminOff.getStatus()).isEqualTo(403);
        assertThat(adminOff.getContentAsString()).contains("ADMIN_OPERATION_NOT_ALLOWED");
        assertThat(row(ADMIN_NO).get("active")).isEqualTo(true);
        assertThat(setActive(admin, "99999998", false).getStatus()).isEqualTo(404);
    }

    @Test
    void 비활성화가_커밋되면_기존_세션은_401_롤백되면_DB와_세션_모두_그대로() throws Exception {
        Client admin = adminLoggedIn();
        assertThat(createUser(admin, "00050001", "최회수", "user1234").getStatus()).isEqualTo(201);
        Client first = client();
        Client second = client();
        assertThat(first.login("00050001", "user1234").getResponse().getStatus()).isEqualTo(200);
        assertThat(second.login("00050001", "user1234").getResponse().getStatus()).isEqualTo(200);

        // 실제 트랜잭션 롤백: DB 값도 세션도 바뀌지 않는다.
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            userService.changeActive(((Number) row(ADMIN_NO).get("id")).longValue(), "00050001", false);
            status.setRollbackOnly();
        });
        assertThat(row("00050001").get("active")).isEqualTo(true);
        assertThat(first.perform(get("/api/auth/me")).getResponse().getStatus()).isEqualTo(200);

        // 커밋: 두 세션 모두 401, 재활성화해도 기존 세션은 돌아오지 않고 새 로그인만 된다.
        assertThat(setActive(admin, "00050001", false).getStatus()).isEqualTo(200);
        assertThat(first.perform(get("/api/auth/me")).getResponse().getContentAsString()).contains("UNAUTHENTICATED");
        assertThat(setActive(admin, "00050001", true).getStatus()).isEqualTo(200);
        assertThat(second.perform(get("/api/auth/me")).getResponse().getStatus()).isEqualTo(401);
        assertThat(client().login("00050001", "user1234").getResponse().getStatus()).isEqualTo(200);
        assertThat(admin.perform(get("/api/auth/me")).getResponse().getStatus()).isEqualTo(200);
    }

    @Test
    void 사용자_목록은_실제_DB의_USER를_사번_순서로_주고_ADMIN은_빼며_시각은_오프셋_포함() throws Exception {
        Client admin = adminLoggedIn();
        // 다른 테스트가 만든 USER와 섞이지 않게 0009로 시작하는 사번만 본다.
        for (String no : List.of("00090003", "00090001", "00090002")) {
            assertThat(createUser(admin, no, "목록" + no.charAt(7), "user1234").getStatus()).isEqualTo(201);
        }
        assertThat(setActive(admin, "00090002", false).getStatus()).isEqualTo(200);
        assertThat(client().login("00090003", "user1234").getResponse().getStatus()).isEqualTo(200);

        MockHttpServletResponse response = admin.perform(get("/api/users").param("size", "100")).getResponse();

        assertThat(response.getStatus()).isEqualTo(200);
        String body = response.getContentAsString();
        List<String> all = JsonPath.read(body, "$.items[*].employee_no");
        assertThat(all).doesNotContain(ADMIN_NO).isSorted();
        assertThat(all.stream().filter(no -> no.startsWith("0009")).toList())
                .containsExactly("00090001", "00090002", "00090003");
        long userCount = jdbc.queryForObject("SELECT count(*) FROM users WHERE role = 'OPERATOR'", Long.class);
        assertThat(JsonPath.<Integer>read(body, "$.total").longValue()).isEqualTo(userCount);

        List<Map<String, Object>> mine = JsonPath.read(body, "$.items[?(@.employee_no =~ /0009.*/)]");
        assertThat(mine).extracting(m -> m.get("active")).containsExactly(true, false, true);
        assertThat(mine.get(0).get("last_login_at")).isNull();
        assertThat(OffsetDateTime.parse((String) mine.get(2).get("last_login_at"))).isNotNull();
        assertThat(OffsetDateTime.parse((String) mine.get(0).get("created_at"))).isNotNull();

        MockHttpServletResponse invalid = admin.perform(get("/api/users").param("page", "-1")).getResponse();
        assertThat(invalid.getStatus()).isEqualTo(400);
        assertThat(invalid.getContentAsString()).contains("VALIDATION_ERROR");
    }

    @Test
    void 로그아웃하면_세션이_끝난다() throws Exception {
        Client admin = adminLoggedIn();
        assertThat(admin.perform(post("/api/auth/logout")).getResponse().getStatus()).isEqualTo(204);
        assertThat(admin.perform(get("/api/auth/me")).getResponse().getStatus()).isEqualTo(401);
    }

    @Test
    void DB_제약이_앱_규칙을_한_번_더_막는다() {
        String hash = passwordEncoder.encode("x1");
        // ADMIN 2명 금지(부분 UNIQUE 인덱스)
        assertThatThrownBy(() -> jdbc.update("INSERT INTO users (employee_no, password_hash, name, role) VALUES ('00000009', ?, 'x', 'ADMIN')", hash))
                .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("uq_users_single_admin");
        // ADMIN 비활성화 금지
        assertThatThrownBy(() -> jdbc.update("UPDATE users SET active = false WHERE employee_no = ?", ADMIN_NO))
                .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("ck_users_admin_active");
        // 사번 형식, 역할 값
        assertThatThrownBy(() -> jdbc.update("INSERT INTO users (employee_no, password_hash, name, role) VALUES ('1234', ?, 'x', 'OPERATOR')", hash))
                .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("ck_users_employee_no");
        assertThatThrownBy(() -> jdbc.update("INSERT INTO users (employee_no, password_hash, name, role) VALUES ('00040001', ?, 'x', 'MANAGER')", hash))
                .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("ck_users_role");
        // 앞자리 0 보존
        jdbc.update("INSERT INTO users (employee_no, password_hash, name, role) VALUES ('00040002', ?, 'x', 'OPERATOR')", hash);
        assertThat(row("00040002").get("employee_no")).isEqualTo("00040002");
    }
}
