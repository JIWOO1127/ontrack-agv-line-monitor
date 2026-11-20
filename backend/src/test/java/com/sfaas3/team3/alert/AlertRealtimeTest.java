package com.sfaas3.team3.alert;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import com.sfaas3.team3.alert.support.AlertWebTestConfig;
import com.sfaas3.team3.common.realtime.RealtimeChannels;
import com.sfaas3.team3.support.FakeUserRepositoryConfig;
import com.sfaas3.team3.tracking.service.TrackingService;
import com.sfaas3.team3.tracking.support.Messages;
import com.sfaas3.team3.tracking.support.StompTestClient;
import com.sfaas3.team3.tracking.support.TrackingWebTestConfig;
import com.sfaas3.team3.user.domain.Role;
import com.sfaas3.team3.user.repository.InMemoryUserRepository;
import java.time.Clock;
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

/**
 * 끝까지: M8에 메시지를 넣으면 → 판정 스레드의 1초 판정 → 저장(메모리 가짜) → /topic/alerts → 로그인한 STOMP 구독자.
 * 장면: M5에 차가 작업 중, BF 2칸이 참, 차체 AGV는 한 대도 신호가 없음 → BF 비움 시간을 몰라 판단 불가
 * (UNKNOWN) → WARNING. 예전에는 CANNOT_CLEAR·CRITICAL이었다(T3-87 4번: 관측 누락만으로 비움 불가를 확정하지 않는다).
 * 기준정보는 실제 JSON(M7 모듈), 기준값도 운영 기준 시트 값이다.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT,
        properties = {"ontrack.tracking.enabled=true", "ontrack.alert.enabled=true"})
@Import({FakeUserRepositoryConfig.class, TrackingWebTestConfig.class, AlertWebTestConfig.class})
class AlertRealtimeTest {

    @LocalServerPort
    int port;

    @Autowired
    InMemoryUserRepository users;

    @Autowired
    PasswordEncoder passwordEncoder;

    @Autowired
    TrackingService tracking;

    @Test
    void BF가_차고_차체_AGV_신호가_없으면_판단_불가_정지_권고가_topic_alerts로_온다() throws Exception {
        users.seed("12345678", passwordEncoder.encode("user1234"), "관제요원", Role.OPERATOR, true);
        StompSession session = new StompTestClient(port).login("12345678", "user1234").connect();
        BlockingQueue<String> alerts = StompTestClient.subscribe(session, RealtimeChannels.ALERTS);
        try {
            Messages msg = new Messages(Clock.systemUTC());
            String body = "PV5-261116-0501";
            send(msg.register(body, "CARGO"));
            send(msg.step(body, "M5", "ARRIVE"));
            send(msg.step(body, "M5", "START"));
            send(msg.lineStatus("BF", "RUN", 2, 2));

            String risk = null;
            // 판정 주기 1초. 단 이 장면은 AGV state를 보내지 않으므로, 앱 시작 뒤 통신 끊김 판정 시간(5초)이
            // 지나야 정지 권고 판정이 시작된다(D-065). 앱 시작에서 여기까지 걸린 시간에 따라 0~5초 더 걸린다
            long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (risk == null && System.nanoTime() < until) {
                String next = alerts.poll(200, TimeUnit.MILLISECONDS);
                if (next != null && next.contains("LINE_STOP_RISK")) {
                    risk = next;
                }
            }

            assertThat(risk).as("10초 안에 정지 권고").isNotNull();
            assertThat((String) JsonPath.read(risk, "$.level")).isEqualTo("WARNING"); // 근거 없이 정지를 권하지 않는다
            assertThat((String) JsonPath.read(risk, "$.target")).isEqualTo("BF");
            assertThat((Object) JsonPath.read(risk, "$.margin_s")).isNull(); // 무한대
            assertThat((String) JsonPath.read(risk, "$.margin_state")).isEqualTo("UNKNOWN"); // 관리자 확인 필요
            assertThat((String) JsonPath.read(risk, "$.causes[0].code")).isEqualTo("BODY_AGV_SHORTAGE");
        } finally {
            session.disconnect();
        }
    }

    private void send(Messages.Msg m) {
        tracking.handle(m.topic(), m.json());
    }
}
