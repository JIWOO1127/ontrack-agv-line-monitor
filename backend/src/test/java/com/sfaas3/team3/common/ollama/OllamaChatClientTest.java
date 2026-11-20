package com.sfaas3.team3.common.ollama;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@ExtendWith(OutputCaptureExtension.class)
class OllamaChatClientTest {
    @Test
    void callsLocalChatAndParsesStructuredContent() throws Exception {
        HttpServer http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicReference<String> request = new AtomicReference<>();
        byte[] response = "{\"message\":{\"content\":\"{\\\"m1\\\":\\\"設定\\\"}\"}}"
                .getBytes(StandardCharsets.UTF_8);
        http.createContext("/api/chat", exchange -> {
            try (exchange) {
                request.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                exchange.sendResponseHeaders(200, response.length);
                exchange.getResponseBody().write(response);
            }
        });
        http.start();
        try {
            var client = new OllamaChatClient("http://127.0.0.1:" + http.getAddress().getPort(), "qwen3:4b");
            var result = client.chat("Translate Settings", Map.of("type", "object"), 100, Duration.ofSeconds(5));
            assertThat(result.map(value -> value.path("m1").asString())).contains("設定");
            JsonNode body = JsonMapper.builder().build().readTree(request.get());
            assertThat(body.path("model").asString()).isEqualTo("qwen3:4b");
            assertThat(body.path("stream").asBoolean()).isFalse();
            assertThat(body.path("format").path("type").asString()).isEqualTo("object");
        } finally {
            http.stop(0);
        }
    }

    @Test
    void 주소가_없으면_호출하지_않고_조용히_빈_값(CapturedOutput output) {
        assertThat(new OllamaChatClient("", "qwen3:4b").chat("p", Map.of(), 10, Duration.ofSeconds(1))).isEmpty();
        assertThat(output).doesNotContain("Ollama");
    }

    @Test
    void 연결_실패와_시간_초과를_구분해_기록한다(CapturedOutput output) throws Exception {
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }
        var refused = new OllamaChatClient("http://127.0.0.1:" + closedPort, "qwen3:4b");
        assertThat(refused.chat("secret prompt", Map.of(), 10, Duration.ofSeconds(2))).isEmpty();
        assertThat(output).contains("Ollama 연결 실패");

        HttpServer http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        http.createContext("/api/chat", exchange -> {
            try (exchange) {
                Thread.sleep(1_000);
                exchange.sendResponseHeaders(200, -1);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        http.start();
        try {
            var slow = new OllamaChatClient("http://127.0.0.1:" + http.getAddress().getPort(), "qwen3:4b");
            assertThat(slow.chat("secret prompt", Map.of(), 10, Duration.ofMillis(200))).isEmpty();
            assertThat(output).contains("Ollama 요청 시간 초과(200ms)").doesNotContain("secret prompt");
        } finally {
            http.stop(0);
        }
    }

    @Test
    void 잘못된_응답을_기록한다(CapturedOutput output) throws Exception {
        String[] bodies = {"{\"message\":{\"content\":\"not json\"}}", "{\"message\":{}}", "oops"};
        AtomicReference<Integer> status = new AtomicReference<>(500);
        AtomicReference<String> body = new AtomicReference<>("");
        HttpServer http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        http.createContext("/api/chat", exchange -> {
            try (exchange) {
                byte[] bytes = body.get().getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(status.get(), bytes.length == 0 ? -1 : bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        http.start();
        try {
            var client = new OllamaChatClient("http://127.0.0.1:" + http.getAddress().getPort(), "qwen3:4b");
            assertThat(client.chat("p", Map.of(), 10, Duration.ofSeconds(5))).isEmpty();
            assertThat(output).contains("Ollama 잘못된 응답: HTTP 500");
            status.set(200);
            for (String value : bodies) {
                body.set(value);
                assertThat(client.chat("p", Map.of(), 10, Duration.ofSeconds(5))).isEmpty();
            }
            assertThat(output).contains("Ollama 잘못된 응답: 내용 없음", "Ollama 잘못된 응답: JSON 형식 아님");
        } finally {
            http.stop(0);
        }
    }
}
