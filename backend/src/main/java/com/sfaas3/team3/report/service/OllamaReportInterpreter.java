package com.sfaas3.team3.report.service;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 서버에서 로컬 Ollama `/api/chat`을 부른다 (T3-74). 브라우저는 Ollama에 직접 닿지 않는다.
 * - 주소가 비어 있으면 쓰지 않는다(503). 클라우드 모델(이름이 ":cloud"로 끝남)은 거부하고 다른 모델로 바꾸지 않는다.
 * - 응답은 정해진 JSON 모양 {"meaning": 문장, "checks": [문장…]}으로 받는다(Ollama structured output).
 *   생각(thinking) 모델이 생각 과정을 본문에 늘어놓아도 형식이 강제된다(qwen3에서 think:false만으로는 부족했음, 11/18 확인).
 *   서버는 모델 문장을 고치지 않고 보고서 종류별 제목(기본 "운영상 의미:"·"다음 확인 항목:") 아래로 엮기만 한다.
 */
@Component
public class OllamaReportInterpreter implements ReportInterpreter {

    private static final Logger log = LoggerFactory.getLogger(OllamaReportInterpreter.class);

    private final String endpoint;
    private final String model;
    private final Duration timeout;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    private final JsonMapper json = JsonMapper.builder().build();

    public OllamaReportInterpreter(@Value("${ontrack.report.ollama-url:}") String baseUrl,
                                   @Value("${ontrack.report.ollama-model:qwen3:4b}") String model,
                                   @Value("${ontrack.report.ollama-timeout-seconds:90}") long timeoutSeconds) {
        this.endpoint = baseUrl == null || baseUrl.isBlank() ? null : baseUrl.replaceFirst("/+$", "") + "/api/chat";
        this.model = model;
        this.timeout = Duration.ofSeconds(timeoutSeconds);
    }

    @Override
    public Interpretation interpret(String prompt, Labels labels) {
        if (endpoint == null) {
            throw new ReportInterpreterException("AI 해석 서버(Ollama) 주소가 설정되지 않았습니다.");
        }
        if (model == null || model.isBlank() || model.endsWith(":cloud")) {
            throw new ReportInterpreterException("로컬 모델만 쓸 수 있습니다. 설정된 모델을 확인해 주세요.");
        }
        String content;
        try {
            String payload = json.writeValueAsString(Map.of(
                    "model", model,
                    "stream", false,
                    // qwen3 같은 생각(thinking) 모델이 출력 길이를 생각 과정에 다 쓰지 않게 끈다 (T3-70 #90과 같음)
                    "think", false,
                    "messages", List.of(Map.of("role", "user", "content", prompt)),
                    "format", SCHEMA,
                    "options", Map.of("temperature", 0.2, "num_predict", 700)));
            HttpRequest request = HttpRequest.newBuilder(URI.create(endpoint)).timeout(timeout)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(payload)).build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                log.warn("Ollama 응답 상태 {}", response.statusCode());
                throw new ReportInterpreterException("AI 해석 서버가 오류로 답했습니다.");
            }
            content = json.readTree(response.body()).path("message").path("content").asString("");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ReportInterpreterException("AI 해석 요청이 중단되었습니다.");
        } catch (IOException | RuntimeException e) {
            if (e instanceof ReportInterpreterException rie) {
                throw rie;
            }
            log.warn("Ollama 호출 실패: {}", e.getClass().getSimpleName());
            throw new ReportInterpreterException("AI 해석 서버에 연결하지 못했거나 시간 안에 답이 없었습니다.");
        }
        String text = compose(stripThinking(content), labels);
        return new Interpretation(model, text);
    }

    /** 모델에 요구하는 응답 모양 */
    static final Map<String, Object> SCHEMA = Map.of(
            "type", "object",
            "properties", Map.of(
                    "meaning", Map.of("type", "string"),
                    "checks", Map.of("type", "array", "items", Map.of("type", "string"))),
            "required", List.of("meaning", "checks"));

    /** {"meaning", "checks"} → "meaning 제목:\n…\n\nchecks 제목:\n- …". 형식이 틀리거나 비면 실패 */
    String compose(String content, Labels labels) {
        JsonNode root;
        try {
            root = json.readTree(content);
        } catch (RuntimeException e) {
            throw new ReportInterpreterException("AI 해석 서버의 응답 형식이 올바르지 않습니다.", true);
        }
        // 모델이 제목을 따라 쓰면 한 번만 남긴다 (이 보고서의 제목, 기본 제목 둘 다)
        String meaning = stripLabel(stripLabel(root.path("meaning").asString("").strip(), labels.meaning()),
                Labels.DEFAULT.meaning()).strip();
        List<String> checks = new ArrayList<>();
        for (JsonNode c : root.path("checks")) {
            String line = BULLET.matcher(c.asString("").strip()).replaceFirst("").strip();
            if (!line.isEmpty()) {
                checks.add(line);
            }
        }
        if (meaning.isEmpty()) {
            throw new ReportInterpreterException("AI 해석 서버가 빈 문장을 돌려주었습니다.", true);
        }
        StringBuilder sb = new StringBuilder(labels.meaning()).append(":\n").append(meaning);
        if (!checks.isEmpty()) {
            sb.append("\n\n").append(labels.checks()).append(':');
            checks.stream().limit(6).forEach(c -> sb.append("\n- ").append(c));
        }
        return sb.toString();
    }

    /** 문장 앞에 "제목:"이 붙어 있으면 뗀다 */
    private static String stripLabel(String text, String label) {
        return Pattern.compile("^" + Pattern.quote(label) + "\\s*[:：]\\s*").matcher(text).replaceFirst("");
    }

    private static final Pattern BULLET = Pattern.compile("^[-*•·]\\s*");

    static String stripThinking(String content) {
        return content == null ? "" : content.replaceAll("(?s)<think>.*?</think>", "").strip();
    }
}
