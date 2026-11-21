package com.sfaas3.team3.report.dev;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import com.sfaas3.team3.report.service.ReportInterpretationService;
import com.sfaas3.team3.report.service.ReportInterpreter;
import com.sfaas3.team3.report.service.ReportInterpreterException;
import com.sun.net.httpserver.HttpServer;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 개발·발표용 AI 연결 서버: 실제 해석 서비스를 DB·로그인 없이 로컬에서만 연다. 모델은 가짜로 바꾼다. */
class DevAiBridgeTest {

    private HttpServer server;
    private String base;
    private final HttpClient http = HttpClient.newHttpClient();
    private final List<String> prompts = new ArrayList<>();
    private String fail;

    @BeforeEach
    void setUp() throws Exception {
        ReportInterpreter fake = (prompt, labels) -> {
            prompts.add(prompt);
            if (fail != null) {
                throw new ReportInterpreterException(fail);
            }
            return new ReportInterpreter.Interpretation("fake-model:1b", labels.meaning() + ":\n문장");
        };
        server = DevAiBridge.start(0, new ReportInterpretationService(fake));
        base = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    private HttpResponse<String> post(String path, String body, String origin) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        if (origin != null) {
            b.header("Origin", origin);
        }
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    @Test
    void 종류에_맞는_지시문으로_해석을_돌려준다_응답_모양은_실제_API와_같다() throws Exception {
        HttpResponse<String> r = post("/api/reports/interpretations",
                "{\"summary\": {\"report\": \"daily\", \"completed\": 12}}", "http://localhost:5173");
        assertThat(r.statusCode()).isEqualTo(200);
        assertThat((String) JsonPath.read(r.body(), "$.model")).isEqualTo("fake-model:1b");
        assertThat((String) JsonPath.read(r.body(), "$.text")).isEqualTo("실적 평가:\n문장");
        assertThat((String) JsonPath.read(r.body(), "$.generated_at")).endsWith("+09:00");
        assertThat((List<?>) JsonPath.read(r.body(), "$.unverified_numbers")).isNotNull();
        assertThat(prompts).hasSize(1);
        assertThat(prompts.get(0)).contains("'일일 실적' 보고서");
    }

    @Test
    void 로컬_화면_출처에만_CORS를_허용한다() throws Exception {
        String body = "{\"summary\": {\"completed\": 1}}";
        assertThat(post("/api/reports/interpretations", body, "http://localhost:5173")
                .headers().firstValue("Access-Control-Allow-Origin")).contains("http://localhost:5173");
        assertThat(post("/api/reports/interpretations", body, "http://127.0.0.1:5199")
                .headers().firstValue("Access-Control-Allow-Origin")).contains("http://127.0.0.1:5199");
        assertThat(post("/api/reports/interpretations", body, "https://evil.example.com")
                .headers().firstValue("Access-Control-Allow-Origin")).isEmpty();
        assertThat(post("/api/reports/interpretations", body, null)
                .headers().firstValue("Access-Control-Allow-Origin")).isEmpty();
    }

    @Test
    void 사전_요청_OPTIONS는_204와_허용_메서드를_알려준다() throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create(base + "/api/reports/interpretations"))
                .header("Origin", "http://localhost:5173")
                .header("Access-Control-Request-Method", "POST")
                .method("OPTIONS", HttpRequest.BodyPublishers.noBody()).build();
        HttpResponse<String> r = http.send(req, HttpResponse.BodyHandlers.ofString());
        assertThat(r.statusCode()).isEqualTo(204);
        assertThat(r.headers().firstValue("Access-Control-Allow-Methods").orElse("")).contains("POST");
        assertThat(r.headers().firstValue("Access-Control-Allow-Headers").orElse("")).contains("Content-Type");
    }

    @Test
    void 입력_오류는_실제_API와_같은_400_형식() throws Exception {
        HttpResponse<String> empty = post("/api/reports/interpretations", "{\"summary\": {}}", null);
        assertThat(empty.statusCode()).isEqualTo(400);
        assertThat((String) JsonPath.read(empty.body(), "$.code")).isEqualTo("VALIDATION_ERROR");
        assertThat((String) JsonPath.read(empty.body(), "$.errors[0].field")).isEqualTo("summary");

        HttpResponse<String> unknown = post("/api/reports/interpretations",
                "{\"summary\": {\"report\": \"finance\", \"x\": 1}}", null);
        assertThat(unknown.statusCode()).isEqualTo(400);
        assertThat((String) JsonPath.read(unknown.body(), "$.errors[0].field")).isEqualTo("summary.report");

        HttpResponse<String> broken = post("/api/reports/interpretations", "이건 JSON이 아님", null);
        assertThat(broken.statusCode()).isEqualTo(400);
        assertThat(prompts).isEmpty();
    }

    @Test
    void 모델이_실패하면_503_AI_UNAVAILABLE() throws Exception {
        fail = "AI 해석 서버(Ollama) 주소가 설정되지 않았습니다.";
        HttpResponse<String> r = post("/api/reports/interpretations", "{\"summary\": {\"completed\": 1}}", null);
        assertThat(r.statusCode()).isEqualTo(503);
        assertThat((String) JsonPath.read(r.body(), "$.code")).isEqualTo("AI_UNAVAILABLE");
        assertThat((String) JsonPath.read(r.body(), "$.message")).isEqualTo(fail);
    }

    @Test
    void 다른_경로는_404_다른_메서드는_405() throws Exception {
        assertThat(post("/api/other", "{}", null).statusCode()).isEqualTo(404);
        HttpRequest get = HttpRequest.newBuilder(URI.create(base + "/api/reports/interpretations")).GET().build();
        assertThat(http.send(get, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(405);
    }

    @Test
    void 내_컴퓨터에서만_열린다() {
        assertThat(server.getAddress().getAddress().isLoopbackAddress()).isTrue();
    }
}
