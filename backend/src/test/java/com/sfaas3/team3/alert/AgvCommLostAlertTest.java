package com.sfaas3.team3.alert;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import com.jayway.jsonpath.JsonPath;
import com.sfaas3.team3.alert.support.AlertWebTestConfig;
import com.sfaas3.team3.common.realtime.RealtimeChannels;
import com.sfaas3.team3.support.ApiTestSupport;
import com.sfaas3.team3.support.ApiTestSupport.Client;
import com.sfaas3.team3.support.FakeUserRepositoryConfig;
import com.sfaas3.team3.tracking.service.TrackingService;
import com.sfaas3.team3.tracking.support.Messages;
import com.sfaas3.team3.tracking.support.StompTestClient;
import com.sfaas3.team3.tracking.support.TrackingWebTestConfig;
import com.sfaas3.team3.user.domain.Role;
import com.sfaas3.team3.user.repository.InMemoryUserRepository;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.messaging.simp.stomp.StompSession;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.context.WebApplicationContext;

/**
 * AGV 통신 끊김 보강(T3-61) 끝까지: FMS task + 운반 중 AGV state → 5초 동안 state 없음 → M8 끊김 판정 →
 * COMM_LOST 경보 → /topic/alerts와 REST(목록·상세)에 같은 causes·actions. 다른 테스트와 겹치지 않게 AGV-B04를 쓴다.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT,
        properties = {"ontrack.tracking.enabled=true", "ontrack.alert.enabled=true"})
@Import({FakeUserRepositoryConfig.class, TrackingWebTestConfig.class, AlertWebTestConfig.class})
class AgvCommLostAlertTest {

    private static final String AGV = "AGV-B04";
    private static final String TASK = "T-B04-0001";

    @LocalServerPort
    int port;

    @Autowired
    WebApplicationContext context;

    @Autowired
    InMemoryUserRepository users;

    @Autowired
    PasswordEncoder passwordEncoder;

    @Autowired
    TrackingService tracking;

    @Test
    void 운반_중_AGV가_끊기면_보강된_causes_actions가_topic_alerts와_REST로_온다() throws Exception {
        users.seed("12345678", passwordEncoder.encode("user1234"), "관제요원", Role.OPERATOR, true);
        StompSession session = new StompTestClient(port).login("12345678", "user1234").connect();
        BlockingQueue<String> alerts = StompTestClient.subscribe(session, RealtimeChannels.ALERTS);
        try {
            Messages msg = new Messages(Clock.systemUTC());
            send(msg.fmsTask(TASK, "TO_DROPOFF", 1).with("agv_id", AGV));
            send(msg.agvState(AGV, 91_001).with("orderId", TASK).with("lastNodeId", "N-BF-OUT")
                    .withJson("nodeStates", "[{\"nodeId\":\"D_S2\",\"sequenceId\":6,\"released\":true}]"));

            // 통신 끊김 판정 시간 5초 + 판정 주기 1초
            String lost = null;
            long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (lost == null && System.nanoTime() < until) {
                String next = alerts.poll(200, TimeUnit.MILLISECONDS);
                if (next != null && next.contains("\"COMM_LOST\"") && next.contains(AGV)) {
                    lost = next;
                }
            }

            assertThat(lost).as("10초 안에 AGV 통신 끊김 경보").isNotNull();
            assertEnriched(lost);

            long id = ((Number) JsonPath.read(lost, "$.id")).longValue();
            Client operator = new Client(ApiTestSupport.mockMvc(context));
            operator.login("12345678", "user1234");
            String detail = operator.perform(get("/api/recommendations/" + id)).getResponse()
                    .getContentAsString(StandardCharsets.UTF_8);
            assertEnriched(detail);
            assertThat((Object) JsonPath.read(detail, "$.causes")).isEqualTo(JsonPath.read(lost, "$.causes"));
            assertThat((Object) JsonPath.read(detail, "$.actions")).isEqualTo(JsonPath.read(lost, "$.actions"));

            String list = operator.perform(get("/api/recommendations")).getResponse()
                    .getContentAsString(StandardCharsets.UTF_8);
            List<String> listed = JsonPath.read(list, "$.items[?(@.id == " + id + ")].causes[*].code");
            assertThat(listed).containsExactly("COMM_LOST", "AGV_LAST_NODE", "AGV_TRANSFER", "AGV_LOAD");
        } finally {
            session.disconnect();
        }
    }

    private static void assertEnriched(String json) {
        assertThat((String) JsonPath.read(json, "$.type")).isEqualTo("COMM_LOST");
        assertThat((String) JsonPath.read(json, "$.level")).isEqualTo("WARNING");
        assertThat((String) JsonPath.read(json, "$.target_kind")).isEqualTo("AGV");
        List<String> codes = JsonPath.read(json, "$.causes[*].code");
        assertThat(codes).containsExactly("COMM_LOST", "AGV_LAST_NODE", "AGV_TRANSFER", "AGV_LOAD");
        List<String> messages = JsonPath.read(json, "$.causes[*].message");
        assertThat(messages.get(0)).startsWith(AGV + " 신호 없음 · 서버 마지막 수신 ");
        assertThat(messages.get(1)).isEqualTo("끊기기 직전 위치: 노드 N-BF-OUT");
        assertThat(messages.get(2)).contains("운반 중 " + TASK, "TO_DROPOFF", "작업 차체 PV5-261116-0003");
        assertThat(messages.get(3)).isEqualTo("끊기기 직전 적재(AGV 보고): 차체 PV5-261116-0003");
        assertThat((String) JsonPath.read(json, "$.actions[0].code")).isEqualTo("FIELD_CHECK");
        assertThat((String) JsonPath.read(json, "$.actions[0].message")).startsWith("현장 확인 필요: " + AGV);
    }

    private void send(Messages.Msg m) {
        tracking.handle(m.topic(), m.json());
    }
}
