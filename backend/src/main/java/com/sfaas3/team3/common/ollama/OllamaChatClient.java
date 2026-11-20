package com.sfaas3.team3.common.ollama;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Ollama /api/chat 호출. URL이 비어 있으면 호출하지 않는다. 실패하면 빈 값을 돌려주고, 연결·시간 초과와
 * 잘못된 응답을 구분해 로그에 남긴다(프롬프트와 응답 내용은 기록하지 않는다).
 */
@Component
public class OllamaChatClient {
    private static final Logger log = LoggerFactory.getLogger(OllamaChatClient.class);
    private final String endpoint;
    private final String model;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build();
    private final JsonMapper json = JsonMapper.builder().build();

    public OllamaChatClient(@Value("${ontrack.alert.ollama-url:}") String baseUrl,
                            @Value("${ontrack.alert.ollama-model:qwen3:4b}") String model) {
        this.endpoint = baseUrl.isBlank() ? null : baseUrl.replaceFirst("/+$", "") + "/api/chat";
        this.model = model;
    }

    public Optional<JsonNode> chat(String prompt, Map<String, ?> schema, int maxTokens, Duration timeout) {
        if (endpoint == null) {
            return Optional.empty();
        }
        HttpResponse<String> response;
        try {
            String payload = json.writeValueAsString(Map.of(
                    "model", model, "stream", false, "think", false,
                    "messages", List.of(Map.of("role", "user", "content", prompt)),
                    "format", schema, "options", Map.of("num_predict", maxTokens, "temperature", 0)));
            HttpRequest request = HttpRequest.newBuilder(URI.create(endpoint)).timeout(timeout)
                    .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(payload)).build();
            response = http.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (HttpTimeoutException e) {
            log.warn("Ollama 요청 시간 초과({}ms): model={}", timeout.toMillis(), model);
            return Optional.empty();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        } catch (IOException | RuntimeException e) {
            log.warn("Ollama 연결 실패: {}, model={}", e.getClass().getSimpleName(), model);
            return Optional.empty();
        }
        if (response.statusCode() != 200) {
            log.warn("Ollama 잘못된 응답: HTTP {}, model={}", response.statusCode(), model);
            return Optional.empty();
        }
        try {
            String content = json.readTree(response.body()).path("message").path("content").asString("");
            if (content.isBlank()) {
                log.warn("Ollama 잘못된 응답: 내용 없음, model={}", model);
                return Optional.empty();
            }
            return Optional.ofNullable(json.readTree(content));
        } catch (RuntimeException e) {
            log.warn("Ollama 잘못된 응답: JSON 형식 아님, model={}", model);
            return Optional.empty();
        }
    }
}
