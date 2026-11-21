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
        final List<Labels> labels = new ArrayList<>();
        /** 비어 있지 않으면 호출마다 하나씩 꺼내 그 문장으로 답한다 */
        final java.util.ArrayDeque<String> scripted = new java.util.ArrayDeque<>();
        /** 비어 있지 않으면 호출마다 하나씩 꺼내 그 실패를 던진다(scripted보다 먼저) */
        final java.util.ArrayDeque<ReportInterpreterException> scriptedFailures = new java.util.ArrayDeque<>();
        String fail;

        @Override
        public Interpretation interpret(String prompt, Labels labels) {
            prompts.add(prompt);
            this.labels.add(labels);
            if (!scriptedFailures.isEmpty()) {
                throw scriptedFailures.poll();
            }
            if (fail != null) {
                throw new ReportInterpreterException(fail);
            }
            if (!scripted.isEmpty()) {
                return new Interpretation("test-model:1b", scripted.poll());
            }
            return new Interpretation("test-model:1b", labels.meaning() + ": 완료 12대, 목표 29대. 4.20분과 7건은 요약에 없다");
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
        interpreter.labels.clear();
        interpreter.scripted.clear();
        interpreter.scriptedFailures.clear();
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
    void 종류_이름이_없으면_관제_근무_정리_지시문과_기본_제목을_쓴다() throws Exception {
        send(operator, SUMMARY);
        assertThat(interpreter.prompts.get(0)).contains("'관제 근무 정리' 보고서");
        assertThat(interpreter.labels.get(0)).isEqualTo(ReportInterpreter.Labels.DEFAULT);
    }

    @Test
    void 종류마다_목적에_맞는_지시문과_응답_제목을_쓴다() throws Exception {
        String[][] cases = {
                {"bottleneck", "'공정 병목' 보고서", "병목 해석", "wait_share_pct"},
                {"daily", "'일일 실적' 보고서", "실적 평가", "plan_pct"},
                {"shift", "'교대 인수인계' 보고서", "인계 요점", "open_alerts"},
                {"quality", "'공정 품질' 보고서", "품질 해석", "first_pass_pct"},
                {"ops", "'관제 근무 정리' 보고서", "운영상 의미", "now_snapshot"},
        };
        for (String[] c : cases) {
            interpreter.prompts.clear();
            interpreter.labels.clear();
            MvcResult r = send(operator, "{\"summary\": {\"report\": \"" + c[0] + "\", \"completed\": 12}}");
            assertThat(r.getResponse().getStatus()).as(c[0]).isEqualTo(200);
            assertThat(interpreter.prompts).as(c[0]).hasSize(1);
            assertThat(interpreter.prompts.get(0)).as(c[0]).contains(c[1]).contains(c[3]);
            assertThat(interpreter.labels.get(0).meaning()).as(c[0]).isEqualTo(c[2]);
            // 응답 문장은 모델이 만든 그대로(여기서는 그 종류의 제목으로 시작)
            assertThat((String) JsonPath.read(body(r), "$.text")).as(c[0]).startsWith(c[2] + ":");
        }
    }

    private static final String ECHO = "품질 해석:\n품질 해석 3문장 이내\n\n추가로 확인할 항목:\n- 추가로 확인할 항목 2~4개";

    @Test
    void 모델이_형식_설명을_그대로_베껴_쓰면_한_번_다시_시도한다() throws Exception {
        interpreter.scripted.add(ECHO);
        interpreter.scripted.add("품질 해석:\n1차 합격률은 75.2%입니다.");
        MvcResult r = send(operator, "{\"summary\": {\"report\": \"quality\", \"first_pass_pct\": 75.2}}");
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        assertThat((String) JsonPath.read(body(r), "$.text")).isEqualTo("품질 해석:\n1차 합격률은 75.2%입니다.");
        assertThat(interpreter.prompts).hasSize(2);
    }

    @Test
    void 세_번_다_형식_설명을_베끼면_503_고정_문장_없이_알린다() throws Exception {
        interpreter.scripted.add(ECHO);
        interpreter.scripted.add(ECHO);
        interpreter.scripted.add(ECHO);
        MvcResult r = send(operator, "{\"summary\": {\"report\": \"quality\", \"first_pass_pct\": 75.2}}");
        assertThat(r.getResponse().getStatus()).isEqualTo(503);
        String json = body(r);
        assertThat((String) JsonPath.read(json, "$.code")).isEqualTo("AI_UNAVAILABLE");
        assertThat((String) JsonPath.read(json, "$.message")).contains("형식 설명");
        assertThat(json).doesNotContain("\"text\"");
        assertThat(interpreter.prompts).hasSize(3); // 처음 + 두 번 더, 그 이상은 부르지 않는다
    }

    private static final String RETRYABLE = "AI 해석 서버가 빈 문장을 돌려주었습니다.";

    @Test
    void 모델이_빈_문장_같은_불량을_내면_한_번_다시_시도한다() throws Exception {
        interpreter.scriptedFailures.add(new ReportInterpreterException(RETRYABLE, true));
        MvcResult r = send(operator, "{\"summary\": {\"report\": \"quality\", \"first_pass_pct\": 75.2}}");
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        assertThat((String) JsonPath.read(body(r), "$.text")).startsWith("품질 해석:");
        assertThat(interpreter.prompts).hasSize(2);
    }

    @Test
    void 불량이_세_번_이어지면_503_마지막_이유로_알린다() throws Exception {
        interpreter.scriptedFailures.add(new ReportInterpreterException(RETRYABLE, true));
        interpreter.scriptedFailures.add(new ReportInterpreterException(RETRYABLE, true));
        interpreter.scriptedFailures.add(new ReportInterpreterException("AI 해석 서버의 응답 형식이 올바르지 않습니다.", true));
        MvcResult r = send(operator, "{\"summary\": {\"report\": \"quality\", \"first_pass_pct\": 75.2}}");
        assertThat(r.getResponse().getStatus()).isEqualTo(503);
        assertThat((String) JsonPath.read(body(r), "$.message")).isEqualTo("AI 해석 서버의 응답 형식이 올바르지 않습니다.");
        assertThat(interpreter.prompts).hasSize(3);
    }

    @Test
    void 두_번_불량이어도_세_번째에_정상이면_성공한다() throws Exception {
        interpreter.scriptedFailures.add(new ReportInterpreterException(RETRYABLE, true));
        interpreter.scriptedFailures.add(new ReportInterpreterException(RETRYABLE, true));
        MvcResult r = send(operator, "{\"summary\": {\"report\": \"shift\", \"completed_this_shift\": 12}}");
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        assertThat((String) JsonPath.read(body(r), "$.text")).startsWith("인계 요점:");
        assertThat(interpreter.prompts).hasSize(3);
    }

    @Test
    void 연결_실패나_시간_초과는_다시_시도하지_않는다() throws Exception {
        interpreter.scriptedFailures.add(new ReportInterpreterException("AI 해석 서버에 연결하지 못했거나 시간 안에 답이 없었습니다."));
        MvcResult r = send(operator, "{\"summary\": {\"report\": \"quality\", \"first_pass_pct\": 75.2}}");
        assertThat(r.getResponse().getStatus()).isEqualTo(503);
        assertThat(interpreter.prompts).hasSize(1); // 시간 초과를 두 번 기다리게 하지 않는다
    }

    @Test
    void 불량_뒤_베낌이_이어져도_호출은_세_번까지() throws Exception {
        // scriptedFailures가 먼저 소진된다: 실패 → 실패 → (그다음 scripted) 베낌 → 세 번에서 멈추고 실패
        interpreter.scriptedFailures.add(new ReportInterpreterException(RETRYABLE, true));
        interpreter.scriptedFailures.add(new ReportInterpreterException(RETRYABLE, true));
        interpreter.scripted.add(ECHO);
        interpreter.scripted.add("품질 해석:\n네 번째는 부르지 않는다");
        MvcResult r = send(operator, "{\"summary\": {\"report\": \"quality\", \"first_pass_pct\": 75.2}}");
        assertThat(r.getResponse().getStatus()).isEqualTo(503);
        assertThat((String) JsonPath.read(body(r), "$.message")).contains("형식 설명");
        assertThat(interpreter.prompts).hasSize(3);
    }

    @Test
    void 정상_응답은_다시_시도하지_않는다() throws Exception {
        send(operator, "{\"summary\": {\"report\": \"quality\", \"first_pass_pct\": 75.2}}");
        assertThat(interpreter.prompts).hasSize(1);
    }

    @Test
    void 알_수_없는_종류_이름은_모델에_보내지_않고_400() throws Exception {
        for (String report : List.of("\"finance\"", "7", "[\"daily\"]", "true")) {
            MvcResult r = send(operator, "{\"summary\": {\"report\": " + report + ", \"completed\": 12}}");
            assertThat(r.getResponse().getStatus()).as(report).isEqualTo(400);
            assertThat((String) JsonPath.read(body(r), "$.errors[0].field")).as(report).isEqualTo("summary.report");
        }
        assertThat(interpreter.prompts).isEmpty();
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
