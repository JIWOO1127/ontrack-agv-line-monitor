package com.sfaas3.team3.alert.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.jayway.jsonpath.JsonPath;
import com.sfaas3.team3.alert.support.AlertWebTestConfig;
import com.sfaas3.team3.alert.support.InMemoryAlertRepository;
import com.sfaas3.team3.support.ApiTestSupport;
import com.sfaas3.team3.support.ApiTestSupport.Client;
import com.sfaas3.team3.support.FakeUserRepositoryConfig;
import com.sfaas3.team3.tracking.service.TrackingService;
import com.sfaas3.team3.tracking.support.Messages;
import com.sfaas3.team3.tracking.support.TrackingWebTestConfig;
import com.sfaas3.team3.user.domain.Role;
import com.sfaas3.team3.user.repository.InMemoryUserRepository;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.context.WebApplicationContext;

/**
 * /api/recommendations (docs/api/alerts.md). 실제 보안 필터·세션. M8·M9를 켜되 DB·브로커 없이,
 * 경보는 M8에 FAULT를 넣어 알림 통로 → 판정 스레드로 만든다.
 */
@SpringBootTest(properties = {"ontrack.tracking.enabled=true", "ontrack.alert.enabled=true"})
@Import({FakeUserRepositoryConfig.class, TrackingWebTestConfig.class, AlertWebTestConfig.class})
class AlertApiTest {

    @Autowired
    WebApplicationContext context;

    @Autowired
    InMemoryUserRepository users;

    @Autowired
    PasswordEncoder passwordEncoder;

    @Autowired
    TrackingService tracking;

    @Autowired
    InMemoryAlertRepository alerts;

    private MockMvc mvc;
    private Client operator;

    @BeforeEach
    void setUp() throws Exception {
        mvc = ApiTestSupport.mockMvc(context);
        users.clear();
        users.seed("12345678", passwordEncoder.encode("user1234"), "관제요원", Role.OPERATOR, true);
        operator = new Client(mvc);
        operator.login("12345678", "user1234");
    }

    /** M8에 FAULT를 넣고, 판정 스레드가 경보를 저장할 때까지 기다린 뒤 그 id */
    private long faultAlert(String equipId) {
        Messages.Msg fault = new Messages(Clock.systemUTC()).equipStatus(equipId, "FAULT");
        tracking.handle(fault.topic(), fault.json());
        await().atMost(Duration.ofSeconds(5)).until(() -> alerts.rows().stream()
                .anyMatch(a -> a.target().equals(equipId) && a.active()));
        return alerts.rows().stream().filter(a -> a.target().equals(equipId) && a.active()).findFirst()
                .orElseThrow().id();
    }

    @Test
    void 로그인_안_하면_401() throws Exception {
        for (String url : List.of("/api/recommendations", "/api/recommendations/1")) {
            assertThat(mvc.perform(get(url)).andReturn().getResponse().getStatus()).as(url).isEqualTo(401);
        }
        Client anonymous = new Client(mvc);
        anonymous.fetchCsrf();
        MvcResult ack = anonymous.perform(post("/api/recommendations/1/acknowledgements"));
        assertThat(ack.getResponse().getStatus()).isEqualTo(401);
        assertThat((String) JsonPath.read(body(ack), "$.code")).isEqualTo("UNAUTHENTICATED");
    }

    @Test
    void 목록과_상세는_alerts_md_모양() throws Exception {
        long id = faultAlert("S3-EQ1");

        String list = body(operator.perform(get("/api/recommendations")));
        assertThat((List<Integer>) JsonPath.read(list, "$.items[*].id")).contains((int) id);
        assertThat((Integer) JsonPath.read(list, "$.total"))
                .isEqualTo(((List<?>) JsonPath.read(list, "$.items")).size());

        MvcResult detail = operator.perform(get("/api/recommendations/" + id));
        assertThat(detail.getResponse().getStatus()).isEqualTo(200);
        Map<String, Object> json = JsonPath.read(body(detail), "$");
        assertThat(json).containsOnlyKeys("id", "type", "level", "status", "target", "target_kind", "margin_s",
                "margin_state", "calc", "causes", "actions", "opened_at", "updated_at", "acked_by", "acked_at",
                "cleared_at");
        assertThat(json).containsEntry("margin_state", null); // 기본 경보는 여유가 없다
        assertThat(json).containsEntry("type", "EQUIP_FAULT").containsEntry("level", "CRITICAL")
                .containsEntry("status", "OPEN").containsEntry("target_kind", "EQUIPMENT");
        assertThat((String) json.get("opened_at")).endsWith("+09:00");
    }

    @Test
    void 확인하면_200_ACKED_같은_확인을_두_번_보내면_409_CONFLICT() throws Exception {
        long id = faultAlert("S3-EQ2");

        MvcResult first = operator.perform(post("/api/recommendations/" + id + "/acknowledgements"));
        assertThat(first.getResponse().getStatus()).isEqualTo(200);
        assertThat((String) JsonPath.read(body(first), "$.status")).isEqualTo("ACKED");
        assertThat((String) JsonPath.read(body(first), "$.acked_by")).isEqualTo("12345678");

        MvcResult second = operator.perform(post("/api/recommendations/" + id + "/acknowledgements"));
        assertThat(second.getResponse().getStatus()).isEqualTo(409);
        Map<String, Object> error = JsonPath.read(body(second), "$");
        assertThat(error).containsOnlyKeys("status", "code", "message", "errors", "ts");
        assertThat(error.get("code")).isEqualTo("CONFLICT");
    }

    @Test
    void 없는_id는_404() throws Exception {
        assertThat(operator.perform(get("/api/recommendations/999999")).getResponse().getStatus()).isEqualTo(404);
        MvcResult ack = operator.perform(post("/api/recommendations/999999/acknowledgements"));
        assertThat(ack.getResponse().getStatus()).isEqualTo(404);
        assertThat((String) JsonPath.read(body(ack), "$.code")).isEqualTo("NOT_FOUND");
    }

    @Test
    void 모르는_상태로_거르면_400() throws Exception {
        MvcResult result = operator.perform(get("/api/recommendations").param("status", "WRONG"));

        assertThat(result.getResponse().getStatus()).isEqualTo(400);
        assertThat((String) JsonPath.read(body(result), "$.code")).isEqualTo("VALIDATION_ERROR");
    }

    private static String body(MvcResult result) throws Exception {
        return result.getResponse().getContentAsString(StandardCharsets.UTF_8);
    }
}
