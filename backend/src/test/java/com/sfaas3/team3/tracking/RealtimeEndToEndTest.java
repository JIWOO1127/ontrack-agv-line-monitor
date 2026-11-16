package com.sfaas3.team3.tracking;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import com.sfaas3.team3.common.realtime.RealtimeChannels;
import com.sfaas3.team3.tracking.support.Messages;
import com.sfaas3.team3.tracking.support.Messages.Msg;
import com.sfaas3.team3.tracking.support.RequiresDocker;
import com.sfaas3.team3.tracking.support.StompTestClient;
import com.sfaas3.team3.tracking.support.TrackingDb;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import org.eclipse.paho.client.mqttv3.MqttClient;
import org.eclipse.paho.client.mqttv3.MqttMessage;
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.messaging.simp.stomp.StompSession;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

/**
 * 끝까지 한 번: Mosquitto → Paho 구독 → M8 → PostgreSQL 저장 → TrackingListener → /ws STOMP → 브라우저 흉내.
 * 앱 전체를 실제 포트로 띄우고, 가짜 없이 진짜 DB·브로커를 쓴다. 보내는 쪽은 재생기 대신 Paho (decision D-046).
 * 로그인 계정은 최초 관리자 환경 변수로 만든다(AdminBootstrapRunner). ADMIN은 OPERATOR 권한을 모두 가진다.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@Testcontainers
@RequiresDocker
class RealtimeEndToEndTest {

    private static final String ADMIN_NO = "00000001";
    private static final String ADMIN_PASSWORD = "admin1234";

    @Container
    static final PostgreSQLContainer PG = TrackingDb.container();

    /** compose.yml mqtt 서비스와 같은 이미지·설정 파일 */
    @Container
    static final GenericContainer<?> MQTT = new GenericContainer<>("eclipse-mosquitto:2.0.22")
            .withExposedPorts(1883)
            .withCopyFileToContainer(
                    MountableFile.forHostPath(Path.of("..", "infra", "mosquitto", "mosquitto.conf")),
                    "/mosquitto/config/mosquitto.conf")
            .waitingFor(Wait.forLogMessage(".*running.*", 1));

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", PG::getJdbcUrl);
        registry.add("spring.datasource.username", PG::getUsername);
        registry.add("spring.datasource.password", PG::getPassword);
        registry.add("spring.flyway.enabled", () -> "true");
        registry.add("ontrack.tracking.enabled", () -> "true");
        registry.add("ontrack.mqtt.url", RealtimeEndToEndTest::mqttUrl);
        registry.add("ontrack.mqtt.client-id", () -> "ontrack-e2e");
        registry.add("BOOTSTRAP_ADMIN_EMPLOYEE_NO", () -> ADMIN_NO);
        registry.add("BOOTSTRAP_ADMIN_NAME", () -> "관리자");
        registry.add("BOOTSTRAP_ADMIN_PASSWORD", () -> ADMIN_PASSWORD);
    }

    @LocalServerPort
    int port;

    private final Messages msg = new Messages(Clock.systemUTC());

    @Test
    void 브로커로_보낸_차량_이벤트가_WebSocket_구독자에게_온다() throws Exception {
        StompSession session = new StompTestClient(port).login(ADMIN_NO, ADMIN_PASSWORD).connect();
        BlockingQueue<String> vehicles = StompTestClient.subscribe(session, RealtimeChannels.VEHICLES);
        BlockingQueue<String> equipments = StompTestClient.subscribe(session, RealtimeChannels.EQUIPMENTS);

        MqttClient publisher = new MqttClient(mqttUrl(), "replay-e2e", new MemoryPersistence());
        publisher.connect();
        try {
            // 구독(MQTT·STOMP)이 모두 붙을 때까지 설비 상태를 0.5초마다 보낸다(새 msg_id)
            String equipment = null;
            for (int i = 0; i < 30 && equipment == null; i++) {
                publish(publisher, msg.equipStatus("S1-PLC1", "RUN"));
                equipment = equipments.poll(500, TimeUnit.MILLISECONDS);
            }
            assertThat(equipment).as("설비 메시지").isNotNull();
            assertThat((String) JsonPath.read(equipment, "$.equip_id")).isEqualTo("S1-PLC1");

            publish(publisher, msg.register("PV5-261116-0301", "CARGO"));

            String vehicle = vehicles.poll(10, TimeUnit.SECONDS);
            assertThat(vehicle).as("차량 메시지").isNotNull();
            assertThat((String) JsonPath.read(vehicle, "$.body_no")).isEqualTo("PV5-261116-0301");
            assertThat((String) JsonPath.read(vehicle, "$.status")).isEqualTo("IN_PROGRESS");
        } finally {
            publisher.disconnect();
            publisher.close();
            session.disconnect();
        }
    }

    private static String mqttUrl() {
        return "tcp://" + MQTT.getHost() + ":" + MQTT.getMappedPort(1883);
    }

    private static void publish(MqttClient client, Msg m) throws Exception {
        MqttMessage message = new MqttMessage(m.json().getBytes(StandardCharsets.UTF_8));
        message.setQos(1);
        client.publish(m.topic(), message);
    }
}
