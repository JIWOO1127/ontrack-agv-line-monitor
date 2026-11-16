package com.sfaas3.team3.tracking.support;

import com.jayway.jsonpath.JsonPath;
import java.lang.reflect.Type;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.HttpCookie;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.springframework.messaging.converter.StringMessageConverter;
import org.springframework.messaging.simp.stomp.StompFrameHandler;
import org.springframework.messaging.simp.stomp.StompHeaders;
import org.springframework.messaging.simp.stomp.StompSession;
import org.springframework.messaging.simp.stomp.StompSessionHandlerAdapter;
import org.springframework.util.MimeTypeUtils;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.messaging.WebSocketStompClient;

/**
 * 브라우저 한 개를 흉내 낸다: HTTP로 로그인해 세션 쿠키를 받고, 그 쿠키로 /ws에 STOMP 연결한다.
 * 받은 메시지는 JSON 문자열 그대로 큐에 쌓는다.
 */
public final class StompTestClient {

    private final int port;
    private final CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
    private final HttpClient http = HttpClient.newBuilder().cookieHandler(cookies).build();

    public StompTestClient(int port) {
        this.port = port;
    }

    /** GET /api/auth/csrf → POST /api/auth/login (CSRF 헤더). 로그인하면 JSESSIONID 쿠키가 생긴다 */
    public StompTestClient login(String employeeNo, String password) throws Exception {
        HttpResponse<String> csrf = http.send(HttpRequest.newBuilder(uri("/api/auth/csrf")).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        String token = JsonPath.read(csrf.body(), "$.token");
        HttpResponse<String> login = http.send(HttpRequest.newBuilder(uri("/api/auth/login"))
                        .header("Content-Type", "application/json")
                        .header("X-XSRF-TOKEN", token)
                        .POST(HttpRequest.BodyPublishers.ofString(
                                "{\"employee_no\":\"" + employeeNo + "\",\"password\":\"" + password + "\"}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        if (login.statusCode() != 200) {
            throw new IllegalStateException("로그인 실패 " + login.statusCode() + " " + login.body());
        }
        return this;
    }

    /**
     * POST /api/auth/logout (CSRF 헤더). ADMIN은 활성 세션이 하나뿐이라(ADMIN_ALREADY_LOGGED_IN),
     * 같은 앱에서 ADMIN으로 다시 로그인하는 테스트가 있으면 끝날 때 부른다 (T3-26)
     */
    public void logout() throws Exception {
        HttpResponse<String> csrf = http.send(HttpRequest.newBuilder(uri("/api/auth/csrf")).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        String token = JsonPath.read(csrf.body(), "$.token");
        http.send(HttpRequest.newBuilder(uri("/api/auth/logout")).header("X-XSRF-TOKEN", token)
                .POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
    }

    /** 세션 쿠키가 있으면 붙여서 연결한다. 없으면 쿠키 없이 연결한다(거부 확인용) */
    public StompSession connect() throws Exception {
        WebSocketStompClient stomp = new WebSocketStompClient(new StandardWebSocketClient());
        stomp.setMessageConverter(new JsonAsStringConverter());
        WebSocketHttpHeaders headers = new WebSocketHttpHeaders();
        for (HttpCookie c : cookies.getCookieStore().getCookies()) {
            if (c.getName().equals("JSESSIONID")) {
                headers.add("Cookie", "JSESSIONID=" + c.getValue());
            }
        }
        return stomp.connectAsync("ws://localhost:" + port + "/ws", headers, new StompSessionHandlerAdapter() {
        }).get(5, TimeUnit.SECONDS);
    }

    /** 구독하고, 받은 메시지 본문(JSON 문자열)을 쌓을 큐를 돌려준다 */
    public static BlockingQueue<String> subscribe(StompSession session, String channel) {
        BlockingQueue<String> received = new LinkedBlockingQueue<>();
        session.subscribe(channel, new StompFrameHandler() {
            @Override
            public Type getPayloadType(StompHeaders headers) {
                return String.class;
            }

            @Override
            public void handleFrame(StompHeaders headers, Object payload) {
                received.add((String) payload);
            }
        });
        return received;
    }

    /** 세션 없이 HTTP GET /ws: Security가 401을 돌려줘야 한다 */
    public HttpResponse<String> getWithoutSession(String path) throws Exception {
        return HttpClient.newHttpClient().send(HttpRequest.newBuilder(uri(path)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private URI uri(String path) {
        return URI.create("http://localhost:" + port + path);
    }

    /** 서버는 application/json으로 보낸다. 테스트는 JSON을 문자열로 받아 JsonPath로 읽는다 */
    private static final class JsonAsStringConverter extends StringMessageConverter {
        JsonAsStringConverter() {
            addSupportedMimeTypes(MimeTypeUtils.APPLICATION_JSON);
        }
    }
}
