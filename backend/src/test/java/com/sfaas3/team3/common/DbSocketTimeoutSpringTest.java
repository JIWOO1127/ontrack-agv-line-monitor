package com.sfaas3.team3.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sfaas3.team3.tracking.support.RequiresDocker;
import com.sfaas3.team3.tracking.support.TrackingDb;
import java.net.SocketTimeoutException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * #32: DB 응답 제한(socketTimeout)은 앱의 커넥션 풀에만 걸리고, Flyway 마이그레이션에는 걸리지 않는다.
 * 빨리 끝나도록 제한을 1초로 줄이고 3초짜리 마이그레이션(db/slow-migration)을 올린다.
 */
@SpringBootTest
@Testcontainers
@RequiresDocker
class DbSocketTimeoutSpringTest {

    @Container
    static final PostgreSQLContainer PG = TrackingDb.container();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", PG::getJdbcUrl);
        registry.add("spring.datasource.username", PG::getUsername);
        registry.add("spring.datasource.password", PG::getPassword);
        registry.add("DB_SOCKET_TIMEOUT_SECONDS", () -> "1");
        registry.add("spring.flyway.enabled", () -> "true");
        registry.add("spring.flyway.locations", () -> "classpath:db/migration,classpath:db/slow-migration");
    }

    @Autowired
    JdbcTemplate jdbc;

    @Test
    void 제한보다_긴_마이그레이션은_끝까지_돌고_앱의_쿼리는_제한에서_끊긴다() {
        // 여기까지 왔으면 앱이 켜졌다 = 3초짜리 마이그레이션이 1초 제한에 끊기지 않았다
        assertThat(jdbc.queryForObject("SELECT success FROM flyway_schema_history WHERE version = '9000'", Boolean.class))
                .isTrue();

        // 같은 3초라도 앱의 풀로 보내면 끊긴다
        assertThatThrownBy(() -> jdbc.execute("SELECT pg_sleep(3)")).hasRootCauseInstanceOf(SocketTimeoutException.class);
    }
}
