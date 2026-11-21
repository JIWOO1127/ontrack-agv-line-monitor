package com.sfaas3.team3.report.dev;

import com.sfaas3.team3.common.exception.ErrorCode;
import com.sfaas3.team3.common.exception.ErrorResponse;
import com.sfaas3.team3.common.exception.RequestValidationException;
import com.sfaas3.team3.report.dto.ReportInterpretationRequest;
import com.sfaas3.team3.report.dto.ReportInterpretationResponse;
import com.sfaas3.team3.report.service.OllamaReportInterpreter;
import com.sfaas3.team3.report.service.ReportInterpretationService;
import com.sfaas3.team3.report.service.ReportInterpreterException;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.regex.Pattern;
import tools.jackson.databind.json.JsonMapper;

/**
 * 개발·발표용 AI 연결 서버 (T3-99). 화면을 가짜 모드(서버 없음)로 띄운 채 AI 해석만 진짜로 보고 싶을 때 쓴다.
 * 실제 백엔드의 해석 서비스({@link ReportInterpretationService})와 Ollama 호출({@link OllamaReportInterpreter})을 그대로 쓰고,
 * DB·로그인·MQTT는 없다. 테스트 소스에 두어 배포물에 들어가지 않는다. 내 컴퓨터(127.0.0.1)에서만 열고, 화면 출처가
 * localhost·127.0.0.1일 때만 CORS를 허용한다.
 *
 * <pre>
 * 환경 변수: DEV_AI_PORT(기본 8787), ONTRACK_REPORT_OLLAMA_URL(기본 http://127.0.0.1:11434),
 *           ONTRACK_REPORT_OLLAMA_MODEL(기본 qwen3:4b), ONTRACK_REPORT_OLLAMA_TIMEOUT_SECONDS(기본 120)
 * 화면: VITE_AI_URL=http://127.0.0.1:8787/api/reports/interpretations (개발 서버에서만 쓰임)
 * </pre>
 */
public final class DevAiBridge {

    static final String PATH = "/api/reports/interpretations";
    private static final Pattern LOCAL_ORIGIN = Pattern.compile("^http://(localhost|127\\.0\\.0\\.1)(:\\d+)?$");
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private DevAiBridge() {
    }

    /** port 0이면 빈 포트를 고른다 (시험용) */
    public static HttpServer start(int port, ReportInterpretationService service) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 0);
        server.createContext("/", ex -> handle(ex, service));
        server.start();
        return server;
    }

    private static void handle(HttpExchange ex, ReportInterpretationService service) throws IOException {
        try {
            cors(ex);
            if (!PATH.equals(ex.getRequestURI().getPath())) {
                send(ex, 404, error(404, ErrorCode.NOT_FOUND, "없는 주소입니다.", List.of()));
            } else if ("OPTIONS".equals(ex.getRequestMethod())) {
                ex.getResponseHeaders().set("Access-Control-Allow-Methods", "POST, OPTIONS");
                ex.getResponseHeaders().set("Access-Control-Allow-Headers", "Content-Type");
                ex.sendResponseHeaders(204, -1);
            } else if (!"POST".equals(ex.getRequestMethod())) {
                send(ex, 405, error(405, ErrorCode.METHOD_NOT_ALLOWED, "POST만 쓸 수 있습니다.", List.of()));
            } else {
                interpret(ex, service);
            }
        } finally {
            ex.close();
        }
    }

    private static void interpret(HttpExchange ex, ReportInterpretationService service) throws IOException {
        byte[] raw = ex.getRequestBody().readAllBytes();
        ReportInterpretationRequest request;
        try {
            request = JSON.readValue(raw, ReportInterpretationRequest.class);
        } catch (RuntimeException e) {
            send(ex, 400, error(400, ErrorCode.VALIDATION_ERROR, "요청 본문이 올바른 JSON이 아닙니다.",
                    List.of(new ErrorResponse.ErrorDetail("body", "JSON 형식이 아닙니다."))));
            return;
        }
        try {
            send(ex, 200, JSON.writeValueAsString(ReportInterpretationResponse.from(service.interpret(request.summary()))));
        } catch (RequestValidationException e) {
            send(ex, 400, error(400, ErrorCode.VALIDATION_ERROR, e.getMessage(), List.of(e.detail())));
        } catch (ReportInterpreterException e) {
            send(ex, 503, error(503, ErrorCode.AI_UNAVAILABLE, e.getMessage(), List.of()));
        }
    }

    private static void cors(HttpExchange ex) {
        String origin = ex.getRequestHeaders().getFirst("Origin");
        if (origin != null && LOCAL_ORIGIN.matcher(origin).matches()) {
            ex.getResponseHeaders().set("Access-Control-Allow-Origin", origin);
            ex.getResponseHeaders().set("Vary", "Origin");
        }
    }

    private static String error(int status, ErrorCode code, String message, List<? extends ErrorResponse.Detail> errors) {
        return JSON.writeValueAsString(ErrorResponse.of(status, code, message, errors));
    }

    private static void send(HttpExchange ex, int status, String body) throws IOException {
        byte[] out = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json;charset=UTF-8");
        ex.sendResponseHeaders(status, out.length);
        ex.getResponseBody().write(out);
    }

    /** Gradle 작업(tools/dev-ai/dev-ai.init.gradle의 devAiBridge)이 부른다 */
    public static void main(String[] args) throws Exception {
        int port = Integer.parseInt(env("DEV_AI_PORT", "8787"));
        String url = env("ONTRACK_REPORT_OLLAMA_URL", "http://127.0.0.1:11434");
        String model = env("ONTRACK_REPORT_OLLAMA_MODEL", "qwen3:4b");
        long timeout = Long.parseLong(env("ONTRACK_REPORT_OLLAMA_TIMEOUT_SECONDS", "120"));
        HttpServer server = start(port, new ReportInterpretationService(new OllamaReportInterpreter(url, model, timeout)));
        System.out.println("개발용 AI 연결 서버: http://127.0.0.1:" + server.getAddress().getPort() + PATH
                + "  (Ollama " + url + ", 모델 " + model + ")");
        System.out.println("화면(개발 서버)에서는 VITE_AI_URL=http://127.0.0.1:" + server.getAddress().getPort() + PATH + " 로 켠다. 끄려면 Ctrl+C");
        Thread.currentThread().join();
    }

    private static String env(String key, String fallback) {
        String v = System.getenv(key);
        return v == null || v.isBlank() ? fallback : v;
    }
}
