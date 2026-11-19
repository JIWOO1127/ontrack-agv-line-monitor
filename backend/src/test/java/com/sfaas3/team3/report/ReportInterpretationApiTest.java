package com.sfaas3.team3.report;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.jayway.jsonpath.JsonPath;
import com.sfaas3.team3.report.service.ReportInterpreter;
import com.sfaas3.team3.report.service.ReportInterpreterException;
import com.sfaas3.team3.support.ApiTestSupport;
import com.sfaas3.team3.support.ApiTestSupport.Client;
import com.sfaas3.team3.support.FakeUserRepositoryConfig;
import com.sfaas3.team3.user.domain.Role;
import com.sfaas3.team3.user.repository.InMemoryUserRepository;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.context.WebApplicationContext;

/** POST /api/reports/interpretations (T3-74, docs/api/report-frontend.md 요청 B). 모델은 가짜로 바꾼다. */
@SpringBootTest
@Import({FakeUserRepositoryConfig.class, ReportInterpretationApiTest.FakeInterpreterConfig.class})
class ReportInterpretationApiTest {

    /** 받은 프롬프트를 남기고, fail이 있으면 그 이유로 실패한다 */
    static class FakeInterpreter implements ReportInterpreter {
        final List<String> prompts = new ArrayList<>();
        String fail;

        @Override
        public Interpretation interpret(String prompt) {
            prompts.add(prompt);
            if (fail != null) {
                throw new ReportInterpreterException(fail);
            }
            return new Interpretation("test-model:1b", "운영상 의미: 완료 12대, 목표 29대. 4.20분과 7건은 요약에 없다");
        }
    }

    @TestConfiguration
    static class FakeInterpreterConfig {
        @Bean
        @Primary
        FakeInterpreter fakeInterpreter() {
            return new FakeInterpreter();
        }
    }

    private static final String SUMMARY = """
            {"summary": {"period": {"from": "2026-11-18T09:00:00+09:00", "to": "2026-11-18T10:00:00+09:00"},
             "production": {"status": "ok", "count": 12, "uph": 12, "target_uph": 29}}}
            """;

    @Autowired
    WebApplicationContext context;

    @Autowired
    InMemoryUserRepository users;

    @Autowired
    PasswordEncoder passwordEncoder;

    @Autowired
    FakeInterpreter interpreter;

    private MockMvc mvc;
    private Client operator;

    @BeforeEach
    void setUp() throws Exception {
        mvc = ApiTestSupport.mockMvc(context);
        users.clear();
        users.seed("12345678", passwordEncoder.encode("user1234"), "관제요원", Role.OPERATOR, true);
        operator = new Client(mvc);
        operator.login("12345678", "user1234");
        interpreter.prompts.clear();
        interpreter.fail = null;
    }

    private MvcResult send(Client client, String body) throws Exception {
        return client.perform(post("/api/reports/interpretations")
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private static String body(MvcResult r) throws Exception {
        return r.getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    @Test
    void 로그인_안_하면_401() throws Exception {
        Client anonymous = new Client(mvc);
        anonymous.fetchCsrf();
        MvcResult r = send(anonymous, SUMMARY);
        assertThat(r.getResponse().getStatus()).isEqualTo(401);
        assertThat(interpreter.prompts).isEmpty();
    }

    @Test
    void 모델이_만든_문장과_모델_이름을_그대로_돌려준다() throws Exception {
        MvcResult r = send(operator, SUMMARY);
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        String json = body(r);
        assertThat((String) JsonPath.read(json, "$.model")).isEqualTo("test-model:1b");
        assertThat((String) JsonPath.read(json, "$.text")).startsWith("운영상 의미: 완료 12대");
        // 요약에 있는 12·29는 통과, 없는 4.20·7은 확인 필요
        assertThat((List<String>) JsonPath.read(json, "$.unverified_numbers")).containsExactly("4.20", "7");
        assertThat((String) JsonPath.read(json, "$.generated_at")).endsWith("+09:00");
        // 프롬프트 = 규칙 + 요약 JSON
        assertThat(interpreter.prompts).hasSize(1);
        assertThat(interpreter.prompts.get(0)).contains("원인이나 인과관계를 단정하지 않는다")
                .contains("\"target_uph\":29");
    }

    @Test
    void 모델이_실패하면_503_AI_UNAVAILABLE_고정_문장_없음() throws Exception {
        interpreter.fail = "AI 해석 서버에 연결하지 못했거나 시간 안에 답이 없었습니다.";
        MvcResult r = send(operator, SUMMARY);
        assertThat(r.getResponse().getStatus()).isEqualTo(503);
        String json = body(r);
        assertThat((String) JsonPath.read(json, "$.code")).isEqualTo("AI_UNAVAILABLE");
        assertThat((String) JsonPath.read(json, "$.message")).isEqualTo(interpreter.fail);
        assertThat(json).doesNotContain("\"text\"");
    }

    @Test
    void 요약이_비었거나_없으면_400() throws Exception {
        for (String b : List.of("{\"summary\": {}}", "{}")) {
            MvcResult r = send(operator, b);
            assertThat(r.getResponse().getStatus()).as(b).isEqualTo(400);
            assertThat((String) JsonPath.read(body(r), "$.errors[0].field")).isEqualTo("summary");
        }
        assertThat(interpreter.prompts).isEmpty();
    }

    @Test
    void 차체_번호나_사번이_들어_있으면_모델에_보내지_않고_400() throws Exception {
        for (String id : List.of("PV5-261118-0003", "12345678")) {
            MvcResult r = send(operator, "{\"summary\": {\"note\": \"" + id + "\"}}");
            assertThat(r.getResponse().getStatus()).as(id).isEqualTo(400);
        }
        assertThat(interpreter.prompts).isEmpty();
    }

    @Test
    void 요약이_너무_길면_400() throws Exception {
        String big = "가".repeat(12_001);
        MvcResult r = send(operator, "{\"summary\": {\"note\": \"" + big + "\"}}");
        assertThat(r.getResponse().getStatus()).isEqualTo(400);
        assertThat(interpreter.prompts).isEmpty();
    }
}
