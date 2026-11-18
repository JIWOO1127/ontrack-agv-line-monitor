package com.sfaas3.team3.tracking;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jayway.jsonpath.JsonPath;
import com.sfaas3.team3.common.realtime.RealtimeChannels;
import com.sfaas3.team3.support.FakeUserRepositoryConfig;
import com.sfaas3.team3.tracking.service.TrackingService;
import com.sfaas3.team3.tracking.support.Messages;
import com.sfaas3.team3.tracking.support.StompTestClient;
import com.sfaas3.team3.tracking.support.TrackingWebTestConfig;
import com.sfaas3.team3.user.domain.Role;
import com.sfaas3.team3.user.repository.InMemoryUserRepository;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.messaging.simp.stomp.StompSession;
import org.springframework.security.crypto.password.PasswordEncoder;

/**
 * /ws STOMP: 실제 포트로 띄우고 로그인 세션 쿠키로 연결한다 (docs/api/tracking.md, decision D-050, D-052).
 * M8은 DB·브로커 없이(TrackingWebTestConfig), 변경은 TrackingService.handle() → TrackingListener로 넣는다.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = "ontrack.tracking.enabled=true")
@Import({FakeUserRepositoryConfig.class, TrackingWebTestConfig.class})
class RealtimeWebSocketTest {

    @LocalServerPort
    int port;

    @Autowired
    InMemoryUserRepository users;

    @Autowired
    PasswordEncoder passwordEncoder;

    @Autowired
    TrackingService tracking;

    private final Messages msg = new Messages(Clock.systemUTC());
    private StompSession session;
    private StompSession other;

    @BeforeEach
    void setUp() {
        users.clear();
        users.seed("12345678", passwordEncoder.encode("user1234"), "관제요원", Role.OPERATOR, true);
    }

    @AfterEach
    void tearDown() {
        for (StompSession s : new StompSession[] {session, other}) {
            if (s != null && s.isConnected()) {
                s.disconnect();
            }
        }
    }

    @Test
    void 구독한_뒤_설비가_바뀌면_topic_equipments로_상세와_같은_모양이_온다() throws Exception {
        session = loggedIn().connect();
        BlockingQueue<String> received = StompTestClient.subscribe(session, RealtimeChannels.EQUIPMENTS);

        String body = sendUntilReceived(received, "S3-EQ1", "FAULT");

        assertThat((String) JsonPath.read(body, "$.equip_id")).isEqualTo("S3-EQ1");
        assertThat((String) JsonPath.read(body, "$.state")).isEqualTo("FAULT");
        assertThat((Object) JsonPath.read(body, "$.recent_events")).isNotNull();
    }

    @Test
    void 차량이_바뀌면_topic_vehicles로_온다() throws Exception {
        session = loggedIn().connect();
        BlockingQueue<String> vehicles = StompTestClient.subscribe(session, RealtimeChannels.VEHICLES);
        BlockingQueue<String> equipments = StompTestClient.subscribe(session, RealtimeChannels.EQUIPMENTS);
        sendUntilReceived(equipments, "S3-EQ2", "RUN"); // 구독이 서버에 닿았는지 확인

        tracking.handle(Messages.VEHICLE_TOPIC, msg.register("PV5-261116-0201", "WAV").json());

        String body = vehicles.poll(5, TimeUnit.SECONDS);
        assertThat(body).isNotNull();
        assertThat((String) JsonPath.read(body, "$.body_no")).isEqualTo("PV5-261116-0201");
    }

    @Test
    void 키트_재고가_바뀌면_topic_kit_stocks로_항목_한_건이_온다() throws Exception {
        session = loggedIn().connect();
        BlockingQueue<String> received = StompTestClient.subscribe(session, RealtimeChannels.KIT_STOCKS);

        String body = null;
        for (int i = 0; i < 25 && body == null; i++) { // 구독이 서버에 닿을 때까지 새 이벤트(새 msg_id·ts)를 넣는다
            Thread.sleep(5); // ts가 앞 이벤트와 같으면 먼저 저장된 것이 남아 발행하지 않는다
            tracking.handle("ontrack/v1/equip/S3-EQ2/event", msg.equipEvent("S3-EQ2", "kit-consumed")
                    .with("kit_code", "KIT-S3").with("stock", -4).json());
            body = received.poll(200, TimeUnit.MILLISECONDS);
        }

        assertThat(body).isNotNull();
        java.util.Map<String, Object> item = JsonPath.read(body, "$");
        assertThat(item).containsOnlyKeys("zone_id", "kit_code", "qty", "max_qty", "reorder_point", "inbound_qty",
                "updated_at");
        assertThat(item).containsEntry("zone_id", "S3").containsEntry("kit_code", "KIT-S3")
                .containsEntry("qty", -4).containsEntry("max_qty", 4).containsEntry("reorder_point", 1)
                .containsEntry("inbound_qty", 0);
        assertThat((String) item.get("updated_at")).endsWith("+09:00");
    }

    @Test
    void 세션_없이_연결하면_거부된다() throws Exception {
        StompTestClient anonymous = new StompTestClient(port);

        HttpResponse<String> response = anonymous.getWithoutSession("/ws");
        assertThat(response.statusCode()).isEqualTo(401);
        assertThat((String) JsonPath.read(response.body(), "$.code")).isEqualTo("UNAUTHENTICATED");

        assertThatThrownBy(anonymous::connect).hasStackTraceContaining("401");
    }

    @Test
    void 브라우저가_topic으로_보낸_가짜_값은_다른_구독자에게_가지_않는다() throws Exception {
        session = loggedIn().connect();
        BlockingQueue<String> received = StompTestClient.subscribe(session, RealtimeChannels.EQUIPMENTS);
        sendUntilReceived(received, "S4-EQ1", "RUN");

        other = loggedIn().connect();
        other.send(RealtimeChannels.EQUIPMENTS, "{\"equip_id\":\"FAKE\",\"state\":\"FAULT\"}");
        tracking.handle("ontrack/v1/equip/S4-EQ1/status", msg.equipStatus("S4-EQ1", "IDLE").json());

        // 1.5초 동안 받은 것을 모두 본다: 진짜 IDLE은 오고, FAKE는 오지 않는다
        java.util.List<String> all = new java.util.ArrayList<>();
        long until = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(1500);
        while (System.nanoTime() < until) {
            String body = received.poll(100, TimeUnit.MILLISECONDS);
            if (body != null) {
                all.add(body);
            }
        }
        assertThat(all).anyMatch(b -> b.contains("\"IDLE\""));
        assertThat(all).noneMatch(b -> b.contains("FAKE"));
    }

    private StompTestClient loggedIn() throws Exception {
        return new StompTestClient(port).login("12345678", "user1234");
    }

    /**
     * SUBSCRIBE는 비동기라 서버에 언제 닿는지 모른다. 받을 때까지 0.2초마다 상태 메시지를 다시 넣는다(새 msg_id).
     */
    private String sendUntilReceived(BlockingQueue<String> queue, String equipId, String state) throws Exception {
        for (int i = 0; i < 25; i++) {
            tracking.handle("ontrack/v1/equip/" + equipId + "/status", msg.equipStatus(equipId, state).json());
            String body = queue.poll(200, TimeUnit.MILLISECONDS);
            if (body != null) {
                queue.clear(); // 여러 번 넣었으면 남은 것은 버린다
                return body;
            }
        }
        throw new AssertionError("5초 안에 " + equipId + " 메시지를 받지 못함");
    }
}
