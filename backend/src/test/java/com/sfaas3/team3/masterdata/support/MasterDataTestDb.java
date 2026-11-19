package com.sfaas3.team3.masterdata.support;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;

/**
 * 기준정보 DB 시험용 일회용 schema. T3_IT_DB_URL(일회용 PostgreSQL)이 있을 때만 쓴다(UserPostgresIntegrationTest와 같은 방식).
 * 프로젝트 DB 포트(5433)를 가리키면 거부한다(AGENTS.md §10). 실행할 때마다 새 schema를 만들고 끝나면 지운다.
 *
 * <p>만드는 것: users(V1, master_data_version.applied_by FK 대상) + 버전 표 변경안 docs/design/master-data-version-schema.sql
 * (두 번 실행해도 되는지도 본다). 변경안은 사람 리뷰 전이라 Flyway가 아니라 여기서 직접 실행한다.
 */
public final class MasterDataTestDb implements AutoCloseable {

    public static final Path VERSION_SCHEMA = Path.of("../docs/design/master-data-version-schema.sql");
    public static final Path AUDIT_SCHEMA = Path.of("../docs/design/master-data-audit-schema.sql");
    static final Path USERS_MIGRATION = Path.of("src/main/resources/db/migration/V1__create_users.sql");

    private final String schema;
    private final DriverManagerDataSource dataSource;

    private MasterDataTestDb(String schema, DriverManagerDataSource dataSource) {
        this.schema = schema;
        this.dataSource = dataSource;
    }

    public static MasterDataTestDb create(String prefix) throws Exception {
        String schema = prefix + "_" + Long.toString(System.nanoTime(), 36);
        for (Path sql : new Path[] {VERSION_SCHEMA, AUDIT_SCHEMA, USERS_MIGRATION}) {
            if (!Files.exists(sql)) {
                throw new IllegalStateException("SQL 파일 없음: " + sql.toAbsolutePath());
            }
        }
        try (Connection c = connect(); Statement s = c.createStatement()) {
            s.execute("CREATE SCHEMA " + schema);
            s.execute("SET search_path TO " + schema);
            ScriptUtils.executeSqlScript(c, new FileSystemResource(USERS_MIGRATION));
            ScriptUtils.executeSqlScript(c, new FileSystemResource(VERSION_SCHEMA));
            ScriptUtils.executeSqlScript(c, new FileSystemResource(VERSION_SCHEMA)); // 두 번 실행해도 된다
            ScriptUtils.executeSqlScript(c, new FileSystemResource(AUDIT_SCHEMA));
            ScriptUtils.executeSqlScript(c, new FileSystemResource(AUDIT_SCHEMA)); // 두 번 실행해도 된다
        }
        String url = baseUrl();
        String sep = url.contains("?") ? "&" : "?";
        return new MasterDataTestDb(schema, new DriverManagerDataSource(url + sep + "currentSchema=" + schema,
                System.getenv("T3_IT_DB_USER"), System.getenv("T3_IT_DB_PASSWORD")));
    }

    public DriverManagerDataSource dataSource() {
        return dataSource;
    }

    @Override
    public void close() throws SQLException {
        try (Connection c = connect(); Statement s = c.createStatement()) {
            s.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
        }
    }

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
}
