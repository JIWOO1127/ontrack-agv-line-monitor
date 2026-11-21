package com.sfaas3.team3.report.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** 서버 측 Ollama 호출 (T3-74). 진짜 Ollama 대신 JDK HttpServer로 /api/chat을 흉내 낸다. */
class OllamaReportInterpreterTest {

    private HttpServer server;
    private final AtomicReference<String> lastBody = new AtomicReference<>();
    private final AtomicInteger calls = new AtomicInteger();

    /** status·본문으로 답하는 가짜 Ollama. delayMs만큼 늦게 답한다 */
    private String start(int status, String responseBody, long delayMs) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/chat", ex -> {
            calls.incrementAndGet();
            lastBody.set(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            try {
                Thread.sleep(delayMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            byte[] out = responseBody.getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(status, out.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(out);
            }
        });
        server.start();
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/";
    }

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    private static String chat(String content) {
        return "{\"message\":{\"role\":\"assistant\",\"content\":" + quote(content) + "},\"done\":true}";
    }

    private static String quote(String s) {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\"";
    }

    @Test
    void 로컬_모델에_보내고_응답_문장을_그대로_돌려준다() throws Exception {
        String url = start(200, chat("<think>속생각</think>{\"meaning\": \"운영상 의미: 실제 생성 문장\", \"checks\": [\"- 첫 확인\", \"\", \"둘째 확인\"]}"), 0);
        var out = new OllamaReportInterpreter(url, "llama3.2:latest", 5).interpret("프롬프트");
        assertThat(out.model()).isEqualTo("llama3.2:latest");
        assertThat(out.text()).isEqualTo("운영상 의미:\n실제 생성 문장\n\n다음 확인 항목:\n- 첫 확인\n- 둘째 확인");
        assertThat(lastBody.get()).contains("\"model\":\"llama3.2:latest\"").contains("\"stream\":false").contains("\"think\":false").contains("\"format\"").contains("\"meaning\"")
                .contains("프롬프트");
    }

    @Test
    void 종류별_제목으로_엮는다_모델이_제목을_따라_써도_한_번만() throws Exception {
        String url = start(200, chat("{\"meaning\": \"병목 해석: 대기는 M1 앞에 몰렸다\", \"checks\": [\"- M1 시간대별 대기 확인\", \"작업 시간과 대조\"]}"), 0);
        var out = new OllamaReportInterpreter(url, "llama3.2:latest", 5)
                .interpret("프롬프트", new ReportInterpreter.Labels("병목 해석", "추가로 확인할 항목"));
        assertThat(out.text()).isEqualTo("병목 해석:\n대기는 M1 앞에 몰렸다\n\n추가로 확인할 항목:\n- M1 시간대별 대기 확인\n- 작업 시간과 대조");
    }

    @Test
    void 제목을_안_정하면_기존_제목을_쓴다() throws Exception {
        String url = start(200, chat("{\"meaning\": \"설명\", \"checks\": [\"확인\"]}"), 0);
        var out = new OllamaReportInterpreter(url, "llama3.2:latest", 5).interpret("프롬프트");
        assertThat(out.text()).isEqualTo("운영상 의미:\n설명\n\n다음 확인 항목:\n- 확인");
    }

    @Test
    void 확인_항목이_없으면_확인_항목_제목은_빼고_종류_제목만_쓴다() throws Exception {
        String url = start(200, chat("{\"meaning\": \"설명\", \"checks\": []}"), 0);
        var out = new OllamaReportInterpreter(url, "llama3.2:latest", 5)
                .interpret("프롬프트", new ReportInterpreter.Labels("인계 요점", "다음 조가 먼저 확인할 항목"));
        assertThat(out.text()).isEqualTo("인계 요점:\n설명");
    }

    @Test
    void 모델이_낸_불량_응답은_다시_시도할_수_있는_실패이고_연결_문제는_아니다() throws Exception {
        // 빈 문장·JSON이 아닌 응답: 모델이 가끔 내는 일시적 불량 → 한 번 더 부르면 된다
        String empty = start(200, chat("{\"meaning\": \"  \", \"checks\": []}"), 0);
        assertThat(retryable(() -> new OllamaReportInterpreter(empty, "qwen3:4b", 5).interpret("p"))).isTrue();
        server.stop(0);
        String notJson = start(200, chat("Okay, let me think about this."), 0);
        assertThat(retryable(() -> new OllamaReportInterpreter(notJson, "qwen3:4b", 5).interpret("p"))).isTrue();
        server.stop(0);
        // 오류 상태·연결 실패·주소 없음·클라우드 모델: 다시 불러도 같다 → 재시도하지 않는다
        String err = start(500, "{\"error\":\"boom\"}", 0);
        assertThat(retryable(() -> new OllamaReportInterpreter(err, "qwen3:4b", 5).interpret("p"))).isFalse();
        assertThat(retryable(() -> new OllamaReportInterpreter("http://127.0.0.1:1", "qwen3:4b", 2).interpret("p"))).isFalse();
        assertThat(retryable(() -> new OllamaReportInterpreter("", "qwen3:4b", 5).interpret("p"))).isFalse();
        assertThat(retryable(() -> new OllamaReportInterpreter(err, "x:cloud", 5).interpret("p"))).isFalse();
    }

    private static boolean retryable(Runnable call) {
        try {
            call.run();
            throw new AssertionError("실패해야 한다");
        } catch (ReportInterpreterException e) {
            return e.retryable();
        }
    }

    @Test
    void 주소가_없으면_부르지_않고_실패() {
        assertThatThrownBy(() -> new OllamaReportInterpreter("", "qwen3:4b", 5).interpret("p"))
                .isInstanceOf(ReportInterpreterException.class).hasMessageContaining("설정되지 않았습니다");
    }

    @Test
    void 클라우드_모델은_거부하고_부르지_않는다() throws Exception {
        String url = start(200, chat("x"), 0);
        assertThatThrownBy(() -> new OllamaReportInterpreter(url, "glm-5.3-flash:cloud", 5).interpret("p"))
                .isInstanceOf(ReportInterpreterException.class).hasMessageContaining("로컬 모델");
        assertThat(calls.get()).isZero();
    }

    @Test
    void 오류_상태면_실패() throws Exception {
        String url = start(404, "{\"error\":\"model not found\"}", 0);
        assertThatThrownBy(() -> new OllamaReportInterpreter(url, "qwen3:4b", 5).interpret("p"))
                .isInstanceOf(ReportInterpreterException.class).hasMessageContaining("오류");
    }

    @Test
    void 빈_문장이면_실패() throws Exception {
        String url = start(200, chat("{\"meaning\": \"  \", \"checks\": []}"), 0);
        assertThatThrownBy(() -> new OllamaReportInterpreter(url, "qwen3:4b", 5).interpret("p"))
                .isInstanceOf(ReportInterpreterException.class).hasMessageContaining("빈 문장");
    }

    @Test
    void 형식이_JSON이_아니면_실패() throws Exception {
        String url = start(200, chat("Okay, let me think about this step by step."), 0);
        assertThatThrownBy(() -> new OllamaReportInterpreter(url, "qwen3:4b", 5).interpret("p"))
                .isInstanceOf(ReportInterpreterException.class).hasMessageContaining("형식");
    }

    @Test
    void 시간_안에_답이_없으면_실패() throws Exception {
        String url = start(200, chat("{\"meaning\":\"늦은 답\",\"checks\":[]}"), 3000);
        assertThatThrownBy(() -> new OllamaReportInterpreter(url, "qwen3:4b", 1).interpret("p"))
                .isInstanceOf(ReportInterpreterException.class).hasMessageContaining("시간 안에");
    }

    @Test
    void 연결할_수_없으면_실패() {
        assertThatThrownBy(() -> new OllamaReportInterpreter("http://127.0.0.1:1", "qwen3:4b", 2).interpret("p"))
                .isInstanceOf(ReportInterpreterException.class).hasMessageContaining("연결하지 못했");
    }
}
