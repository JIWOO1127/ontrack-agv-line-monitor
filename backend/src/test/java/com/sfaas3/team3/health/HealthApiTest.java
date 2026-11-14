package com.sfaas3.team3.health;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.sfaas3.team3.health.repository.DbClock;
import com.sfaas3.team3.support.FakeUserRepositoryConfig;
import jakarta.servlet.Filter;
import java.time.OffsetDateTime;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/**
 * GET /api/health 응답 계약 고정 테스트.
 * 실제 스프링 컨텍스트 + 보안 필터로 호출한다(인증 없이). DB는 가짜 DbClock·UserRepository로 바꾼다.
 */
@SpringBootTest
@Import(FakeUserRepositoryConfig.class)
class HealthApiTest {

    static final OffsetDateTime DB_TIME = OffsetDateTime.parse("2026-11-14T09:00:00+09:00");

    @Autowired
    WebApplicationContext context;

    @Autowired
    SwitchableDbClock dbClock;

    MockMvc mvc;

    @BeforeEach
    void setUp() {
        dbClock.down = false;
        Filter securityFilter = context.getBean("springSecurityFilterChain", Filter.class);
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(securityFilter).build();
    }

    @Test
    void DB_정상이면_200과_status_db_dbTime() throws Exception {
        String body = mvc.perform(get("/api/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"))
                .andExpect(jsonPath("$.db").value("UP"))
                .andExpect(jsonPath("$.dbTime").isString())
                .andReturn().getResponse().getContentAsString();

        // 필드는 정확히 세 개(status, db, dbTime)이고, dbTime은 DB가 준 시각과 같은 순간이다.
        assertThat(JsonPath.<Map<String, Object>>read(body, "$").keySet())
                .containsExactlyInAnyOrder("status", "db", "dbTime");
        String dbTime = JsonPath.read(body, "$.dbTime");
        assertThat(OffsetDateTime.parse(dbTime).toInstant()).isEqualTo(DB_TIME.toInstant());
    }

    @Test
    void DB_실패하면_503과_dbTime_null() throws Exception {
        dbClock.down = true;

        String body = mvc.perform(get("/api/health"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(content().json("""
                        {"status":"UP","db":"DOWN","dbTime":null}
                        """, JsonCompareMode.STRICT))
                .andReturn().getResponse().getContentAsString();

        // dbTime 키가 빠지지 않고 null로 있어야 한다.
        Map<String, Object> json = JsonPath.read(body, "$");
        assertThat(json).containsOnlyKeys("status", "db", "dbTime");
        assertThat(json.get("dbTime")).isNull();
    }

    static class SwitchableDbClock implements DbClock {

        volatile boolean down;

        @Override
        public OffsetDateTime now() {
            if (down) {
                throw new IllegalStateException("db down");
            }
            return DB_TIME;
        }
    }

    @TestConfiguration
    static class TestBeans {

        @Bean
        @Primary
        SwitchableDbClock switchableDbClock() {
            return new SwitchableDbClock();
        }
    }
}
