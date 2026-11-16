package com.sfaas3.team3.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sfaas3.team3.user.domain.Role;
import com.sfaas3.team3.user.domain.User;
import com.sfaas3.team3.user.repository.JdbcUserRepository;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.core.io.FileSystemResource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;

/**
 * users 스키마 변경안(docs/design/users-schema.sql = Flyway V1 후보)을 일회용 PostgreSQL에서 확인한다.
 * 1) 빈 DB: 테이블·제약이 만들어지고, 두 번 실행해도 오류·중복이 없다.
 * 2) 예전 변경안(역할 'USER')을 손으로 적용한 DB: 계정을 지우지 않고 역할만 'OPERATOR'로 바꾼다.
 *
 * <p>T3_IT_DB_URL이 있을 때만 실행한다(UserPostgresIntegrationTest와 같은 조건). 실행마다 새 schema를 만들고 끝나면 지운다.
 * 프로젝트 DB 포트(5433)는 거부한다(AGENTS.md §10).
 */
@EnabledIfEnvironmentVariable(named = "T3_IT_DB_URL", matches = ".+")
class UsersSchemaMigrationPostgresTest {

    /** T3-6 처음 변경안(커밋 78f42a7의 users-schema.sql). 역할 값이 'USER'였다. */
    static final String LEGACY_SCHEMA = """
            CREATE TABLE users (
                id            bigint       GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
                employee_no   varchar(8)   NOT NULL,
                password_hash varchar(100) NOT NULL,
                name          varchar(50)  NOT NULL,
                role          varchar(10)  NOT NULL,
                active        boolean      NOT NULL DEFAULT true,
                created_by    bigint       NULL REFERENCES users (id),
                created_at    timestamptz  NOT NULL DEFAULT now(),
                updated_by    bigint       NULL REFERENCES users (id),
                updated_at    timestamptz  NOT NULL DEFAULT now(),
                last_login_at timestamptz  NULL,
                CONSTRAINT uq_users_employee_no UNIQUE (employee_no),
                CONSTRAINT ck_users_employee_no CHECK (employee_no ~ '^[0-9]{8}$'),
                CONSTRAINT ck_users_role CHECK (role IN ('ADMIN', 'USER')),
                CONSTRAINT ck_users_admin_active CHECK (role <> 'ADMIN' OR active)
            );
            CREATE UNIQUE INDEX uq_users_single_admin ON users (role) WHERE role = 'ADMIN';
            """;

    String schema;
    JdbcTemplate jdbc;
    DriverManagerDataSource dataSource;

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

    @BeforeEach
    void createSchema() throws Exception {
        schema = "it_mig_" + Long.toString(System.nanoTime(), 36);
        try (Connection c = connect(); Statement s = c.createStatement()) {
            s.execute("CREATE SCHEMA " + schema);
        }
        String sep = baseUrl().contains("?") ? "&" : "?";
        dataSource = new DriverManagerDataSource(baseUrl() + sep + "currentSchema=" + schema,
                System.getenv("T3_IT_DB_USER"), System.getenv("T3_IT_DB_PASSWORD"));
        jdbc = new JdbcTemplate(dataSource);
    }

    @AfterEach
    void dropSchema() throws SQLException {
        try (Connection c = connect(); Statement s = c.createStatement()) {
            s.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
        }
    }

    // ---- 1) 빈 DB ----

    @Test
    void 빈_DB에_적용하면_users와_제약이_생기고_두_번_실행해도_그대로다() throws Exception {
        applyProposedV1();
        jdbc.update("INSERT INTO users (employee_no, password_hash, name, role) VALUES ('00000001', 'h', '관리자', 'ADMIN')");
        jdbc.update("INSERT INTO users (employee_no, password_hash, name, role) VALUES ('00012345', 'h', '김영', 'OPERATOR')");

        applyProposedV1();

        assertThat(jdbc.queryForObject("SELECT count(*) FROM users", Long.class)).isEqualTo(2);
        assertConstraints();
    }

    // ---- 2) 예전 변경안(USER)을 적용한 DB ----

    @Test
    void 예전_USER_행이_있으면_지금_앱은_그_계정을_읽지_못한다() throws Exception {
        legacyDbWithAccounts();

        // 재현: 역할 문자열 'USER'는 Role에 없다 → 로그인 처리 중 500(INTERNAL_ERROR)
        assertThatThrownBy(() -> new JdbcUserRepository(jdbc).findByEmployeeNo("00012345"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void 예전_DB에_적용하면_계정을_보존하고_USER만_OPERATOR로_바꾼다() throws Exception {
        legacyDbWithAccounts();
        Map<String, Object> before = jdbc.queryForMap(
                "SELECT id, password_hash, name, active, created_by, created_at, updated_at, last_login_at "
                        + "FROM users WHERE employee_no = '00012345'");

        applyProposedV1();

        assertThat(jdbc.queryForList("SELECT employee_no, role FROM users ORDER BY employee_no"))
                .containsExactly(Map.of("employee_no", "00000001", "role", "ADMIN"),
                        Map.of("employee_no", "00012345", "role", "OPERATOR"),
                        Map.of("employee_no", "00012346", "role", "OPERATOR"));
        // 역할 말고는 그대로(비밀번호 해시, 비활성 상태, 만든 사람, 시각).
        assertThat(jdbc.queryForMap("SELECT id, password_hash, name, active, created_by, created_at, updated_at, "
                + "last_login_at FROM users WHERE employee_no = '00012345'")).isEqualTo(before);
        assertThat(jdbc.queryForObject("SELECT active FROM users WHERE employee_no = '00012346'", Boolean.class))
                .isFalse();
        // 앱이 다시 읽을 수 있다.
        User user = new JdbcUserRepository(jdbc).findByEmployeeNo("00012345").orElseThrow();
        assertThat(user.role()).isEqualTo(Role.OPERATOR);
        assertConstraints();

        applyProposedV1(); // 한 번 더 실행해도 그대로
        assertThat(jdbc.queryForObject("SELECT count(*) FROM users WHERE role = 'OPERATOR'", Long.class)).isEqualTo(2);
    }

    // ---- 도구 ----

    void applyProposedV1() throws Exception {
        Path sql = Path.of(System.getenv().getOrDefault("T3_IT_SCHEMA_SQL", "../docs/design/users-schema.sql"));
        assertThat(Files.exists(sql)).as("스키마 변경안 파일 " + sql.toAbsolutePath()).isTrue();
        try (Connection c = dataSource.getConnection()) {
            ScriptUtils.executeSqlScript(c, new FileSystemResource(sql));
        }
    }

    void legacyDbWithAccounts() throws Exception {
        try (Connection c = dataSource.getConnection(); Statement s = c.createStatement()) {
            s.execute(LEGACY_SCHEMA);
        }
        jdbc.update("INSERT INTO users (employee_no, password_hash, name, role) VALUES ('00000001', 'admin-hash', '관리자', 'ADMIN')");
        long adminId = jdbc.queryForObject("SELECT id FROM users WHERE employee_no = '00000001'", Long.class);
        jdbc.update("INSERT INTO users (employee_no, password_hash, name, role, created_by, updated_by, last_login_at) "
                + "VALUES ('00012345', 'user-hash', '김영', 'USER', ?, ?, now() - interval '1 day')", adminId, adminId);
        jdbc.update("INSERT INTO users (employee_no, password_hash, name, role, active, created_by, updated_by) "
                + "VALUES ('00012346', 'user-hash2', '박비활성', 'USER', false, ?, ?)", adminId, adminId);
    }

    /** 지금 계약의 제약: 역할은 ADMIN·OPERATOR만, ADMIN 1명, ADMIN 비활성화 금지, 사번 형식·중복. */
    void assertConstraints() {
        assertThatThrownBy(() -> jdbc.update(
                "INSERT INTO users (employee_no, password_hash, name, role) VALUES ('00099999', 'h', 'x', 'USER')"))
                .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("ck_users_role");
        assertThatThrownBy(() -> jdbc.update(
                "INSERT INTO users (employee_no, password_hash, name, role) VALUES ('00099998', 'h', 'x', 'ADMIN')"))
                .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("uq_users_single_admin");
        assertThatThrownBy(() -> jdbc.update("UPDATE users SET active = false WHERE role = 'ADMIN'"))
                .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("ck_users_admin_active");
        assertThatThrownBy(() -> jdbc.update(
                "INSERT INTO users (employee_no, password_hash, name, role) VALUES ('1234', 'h', 'x', 'OPERATOR')"))
                .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("ck_users_employee_no");
        assertThatThrownBy(() -> jdbc.update(
                "INSERT INTO users (employee_no, password_hash, name, role) VALUES ('00012345', 'h', 'x', 'OPERATOR')"))
                .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("uq_users_employee_no");
    }
}
