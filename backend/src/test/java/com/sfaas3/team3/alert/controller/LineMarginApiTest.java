package com.sfaas3.team3.alert.controller;

import static com.sfaas3.team3.alert.support.AlertFixtures.T0;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import com.jayway.jsonpath.JsonPath;
import com.sfaas3.team3.alert.domain.AlertLevel;
import com.sfaas3.team3.alert.domain.LineMarginSample;
import com.sfaas3.team3.alert.domain.LineStopCause;
import com.sfaas3.team3.alert.domain.MarginState;
import com.sfaas3.team3.alert.support.AlertWebTestConfig;
import com.sfaas3.team3.alert.support.InMemoryLineMarginRepository;
import com.sfaas3.team3.support.ApiTestSupport;
import com.sfaas3.team3.support.ApiTestSupport.Client;
import com.sfaas3.team3.support.FakeUserRepositoryConfig;
import com.sfaas3.team3.tracking.support.TrackingWebTestConfig;
import com.sfaas3.team3.user.domain.Role;
import com.sfaas3.team3.user.repository.InMemoryUserRepository;
import java.nio.charset.StandardCharsets;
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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.context.WebApplicationContext;

/**
 * GET /api/line-margins, GET /api/line-stop-causes (docs/api/line-margins.md, T3-100). 실제 보안 필터·세션.
 * 저장소는 메모리 가짜(AlertWebTestConfig). 시각은 .param()으로 그대로 넣는다(URL 문자열에 %2B를 쓰면 MockMvc가
 * %252B로 다시 인코딩해 서버가 "%2B" 글자를 받는다).
 */
@SpringBootTest(properties = {"ontrack.tracking.enabled=true", "ontrack.alert.enabled=true",
        "ontrack.alert.ollama-url="})
@Import({FakeUserRepositoryConfig.class, TrackingWebTestConfig.class, AlertWebTestConfig.class})
class LineMarginApiTest {

    private static final String FROM = "2026-11-16T18:00:00+09:00"; // = T0
    private static final String TO = "2026-11-16T18:01:00+09:00";

    @Autowired
    WebApplicationContext context;

    @Autowired
    InMemoryUserRepository users;

    @Autowired
    PasswordEncoder passwordEncoder;

    @Autowired
    InMemoryLineMarginRepository margins;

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

    /** GET url?from=&to=. null이면 그 파라미터를 보내지 않는다 */
    private static MockHttpServletRequestBuilder range(String url, String from, String to) {
        MockHttpServletRequestBuilder b = get(url);
        if (from != null) {
            b.param("from", from);
        }
        if (to != null) {
            b.param("to", to);
        }
        return b;
    }

    private static String body(MvcResult r) {
        return new String(r.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8);
    }

    @Test
    void 로그인_안_하면_401() throws Exception {
        for (String url : List.of("/api/line-margins", "/api/line-stop-causes")) {
            assertThat(mvc.perform(range(url, FROM, TO)).andReturn().getResponse().getStatus()).as(url)
                    .isEqualTo(401);
        }
    }

    @Test
    void 여유_이력은_items_total_모양이고_무한대는_null() throws Exception {
        margins.insert(new LineMarginSample(T0.plusSeconds(5), null, MarginState.CANNOT_CLEAR, AlertLevel.CRITICAL,
                LineStopCause.AGV_SHORTAGE, 52, null, null, 0, 2));

        MvcResult r = operator.perform(range("/api/line-margins", FROM, TO));

        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        assertThat((Integer) JsonPath.read(body(r), "$.total")).isEqualTo(1);
        Map<String, Object> item = JsonPath.read(body(r), "$.items[0]");
        assertThat(item).containsOnlyKeys("at", "margin_s", "margin_state", "level", "primary_cause", "t_full_s",
                "t_clear_s", "eta_agv_s", "eta_cell_s", "bf_occupied");
        assertThat(item).containsEntry("at", "2026-11-16T18:00:05+09:00").containsEntry("margin_s", null)
                .containsEntry("margin_state", "CANNOT_CLEAR").containsEntry("t_clear_s", null)
                .containsEntry("primary_cause", "AGV_SHORTAGE").containsEntry("bf_occupied", 2);
    }

    @Test
    void 원인_집계는_stop_risk와_warning_only를_준다() throws Exception {
        MvcResult r = operator.perform(range("/api/line-stop-causes", FROM, TO));

        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        Map<String, Object> json = JsonPath.read(body(r), "$");
        assertThat(json).containsOnlyKeys("from", "to", "stop_risk", "warning_only");
        assertThat(json).containsEntry("from", "2026-11-16T18:00:00+09:00");
        assertThat((List<?>) json.get("stop_risk")).isEmpty();
    }

    @Test
    void 기간_상한을_넘거나_값이_없거나_형식이_틀리면_400_VALIDATION_ERROR() throws Exception {
        List<MockHttpServletRequestBuilder> bad = List.of(
                range("/api/line-margins", FROM, "2026-11-17T18:00:01+09:00"), // 24시간 초과
                range("/api/line-margins", null, TO),
                range("/api/line-margins", "yesterday", TO),
                range("/api/line-stop-causes", FROM, "2026-12-17T18:00:01+09:00"), // 31일 초과
                range("/api/line-stop-causes", TO, FROM));
        List<String> reasons = List.of("24시간", "필수", "ISO-8601", "31일", "앞이어야"); // 맞는 이유로 400인지
        for (int i = 0; i < bad.size(); i++) {
            String url = "요청 " + i;
            MvcResult r = operator.perform(bad.get(i));
            assertThat(r.getResponse().getStatus()).as(url).isEqualTo(400);
            assertThat((String) JsonPath.read(body(r), "$.code")).as(url).isEqualTo("VALIDATION_ERROR");
            assertThat((String) JsonPath.read(body(r), "$.message")).as(url).contains(reasons.get(i));
        }
    }
}
