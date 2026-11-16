package com.sfaas3.team3.plan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.jayway.jsonpath.JsonPath;
import com.sfaas3.team3.plan.mqtt.MessagePublisher;
import com.sfaas3.team3.plan.support.FakeMessagePublisher;
import com.sfaas3.team3.support.ApiTestSupport;
import com.sfaas3.team3.support.ApiTestSupport.Client;
import com.sfaas3.team3.tracking.support.RequiresDocker;
import com.sfaas3.team3.tracking.support.TrackingDb;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.context.WebApplicationContext;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Flyway V4가 반영된 뒤의 실제 구성(17시 30분 통합 시험과 같은 순서). 앱이 뜨면서 일회용 PostgreSQL 17에 V1~V4를 반영하고,
 * HTTP로 업로드 201 → 같은 파일 200 → 목록 200 → 발행 200 → 재발행 409를 확인한다. 501이 나오면 안 된다.
 * MQTT 발행은 가짜 발행기(FakeMessagePublisher)로 바꾼다. 팀 브로커에 retained 계획을 남기지 않는다.
 */
@SpringBootTest
@Testcontainers
@RequiresDocker
@Import(PlanApiPostgresTest.FakePublisherConfig.class)
class PlanApiPostgresTest {

    static final String ADMIN_NO = "00000001";
    static final String ADMIN_PASSWORD = "admin1234";
    static final Path OK_CSV = Path.of("../docs/design/fixtures/plan/plan-it-ok.csv");
    static final String PLAN = "PLAN-IT-261116-1730";

    @Container
    static final PostgreSQLContainer PG = TrackingDb.container();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", PG::getJdbcUrl);
        registry.add("spring.datasource.username", PG::getUsername);
        registry.add("spring.datasource.password", PG::getPassword);
        // 테스트 기본값(src/test/resources/application.properties)으로 꺼 둔 것을 이 테스트에서만 켠다
        registry.add("spring.flyway.enabled", () -> "true");
        registry.add("BOOTSTRAP_ADMIN_EMPLOYEE_NO", () -> ADMIN_NO);
        registry.add("BOOTSTRAP_ADMIN_NAME", () -> "관리자");
        registry.add("BOOTSTRAP_ADMIN_PASSWORD", () -> ADMIN_PASSWORD);
    }

    @TestConfiguration
    static class FakePublisherConfig {
        @Bean
        @Primary
        FakeMessagePublisher fakePlanMessagePublisher() {
            return new FakeMessagePublisher();
        }
    }

    @Autowired
    WebApplicationContext context;

    @Autowired
    FakeMessagePublisher publisher;

    @Autowired
    MessagePublisher planPublisherInUse;

    @Test
    void V4_반영_뒤_업로드_201_재전송_200_목록_200_발행_200_재발행_409() throws Exception {
        assertThat(planPublisherInUse).isSameAs(publisher);
        Client admin = new Client(ApiTestSupport.mockMvc(context));
        assertThat(admin.login(ADMIN_NO, ADMIN_PASSWORD).getResponse().getStatus()).isEqualTo(200);
        byte[] file = Files.readAllBytes(OK_CSV);

        MockHttpServletResponse created = upload(admin, file);
        assertThat(created.getStatus()).as(body(created)).isEqualTo(201);
        assertThat(JsonPath.<String>read(body(created), "$.plan_id")).isEqualTo(PLAN);
        assertThat(JsonPath.<Boolean>read(body(created), "$.duplicate")).isFalse();

        MockHttpServletResponse again = upload(admin, file);
        assertThat(again.getStatus()).as(body(again)).isEqualTo(200);
        assertThat(JsonPath.<Boolean>read(body(again), "$.duplicate")).isTrue();

        MockHttpServletResponse list = admin.perform(get("/api/plans")).getResponse();
        assertThat(list.getStatus()).as(body(list)).isEqualTo(200);
        assertThat(JsonPath.<Integer>read(body(list), "$.total")).isEqualTo(1);
        assertThat(JsonPath.<String>read(body(list), "$.items[0].plan_id")).isEqualTo(PLAN);

        MockHttpServletResponse released = admin.perform(post("/api/plans/" + PLAN + "/releases")).getResponse();
        assertThat(released.getStatus()).as(body(released)).isEqualTo(200);
        assertThat(JsonPath.<String>read(body(released), "$.status")).isEqualTo("RELEASED");
        assertThat(publisher.acked).hasSize(1);
        assertThat(publisher.acked.get(0).topic()).isEqualTo("ontrack/v1/plan/released");

        MockHttpServletResponse twice = admin.perform(post("/api/plans/" + PLAN + "/releases")).getResponse();
        PlanUploadApiTest.assertErrorShape(twice, 409, "CONFLICT");
        assertThat(publisher.acked).as("재발행은 MQTT로 다시 보내지 않는다").hasSize(1);
    }

    private static MockHttpServletResponse upload(Client client, byte[] file) throws Exception {
        return client.perform(multipart("/api/plans")
                .file(new MockMultipartFile("file", "plan-it-ok.csv", "text/csv", file))).getResponse();
    }

    private static String body(MockHttpServletResponse res) throws Exception {
        return res.getContentAsString(StandardCharsets.UTF_8);
    }
}
