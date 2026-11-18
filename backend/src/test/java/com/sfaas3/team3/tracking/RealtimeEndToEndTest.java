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
import org.junit.jupiter.api.BeforeAll;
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

    @BeforeAll
    static void migrateWithKitSupplyProposal() {
        TrackingDb.migrate(PG);
    }

    @Test
    void 브로커로_보낸_차량_이벤트가_WebSocket_구독자에게_온다() throws Exception {
        StompTestClient client = new StompTestClient(port).login(ADMIN_NO, ADMIN_PASSWORD);
        StompSession session = client.connect();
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
            client.logout(); // ADMIN 세션은 하나뿐: 다음 테스트가 다시 로그인할 수 있게
        }
    }

    /** T3-26: FMS가 브로커로 보낸 배정·task → M8 → /topic/tasks. 배정을 먼저 보낸다(실제 FMS 순서) */
    @Test
    void 브로커로_보낸_FMS_task가_WebSocket_구독자에게_배정과_함께_온다() throws Exception {
        StompTestClient client = new StompTestClient(port).login(ADMIN_NO, ADMIN_PASSWORD);
        StompSession session = client.connect();
        BlockingQueue<String> tasks = StompTestClient.subscribe(session, RealtimeChannels.TASKS);

        MqttClient publisher = new MqttClient(mqttUrl(), "fms-e2e", new MemoryPersistence());
        publisher.connect();
        try {
            // 구독(MQTT·STOMP)이 붙을 때까지 revision을 올려 가며 0.5초마다 보낸다(옛 revision은 반영되지 않으므로)
            String taskId = "PLAN-E2E-01-1-1-L1";
            publish(publisher, msg.fmsAssignment(taskId, "AGV-B02"));
            String task = null;
            for (int revision = 2; revision < 32 && task == null; revision++) {
                publish(publisher, msg.fmsTask(taskId, "ASSIGNED", revision).with("agv_id", "AGV-B02"));
                task = tasks.poll(500, TimeUnit.MILLISECONDS);
            }
            assertThat(task).as("task 메시지").isNotNull();
            assertThat((String) JsonPath.read(task, "$.task_id")).isEqualTo(taskId);
            assertThat((String) JsonPath.read(task, "$.status")).isEqualTo("ASSIGNED");
            // 배정이 task보다 먼저 왔어도 붙어 있다. 단, 구독이 붙기 전에 배정이 브로커를 지나갔으면 null일 수 있어
            // 배정을 한 번 더 보내 task가 있는 상태의 배정 알림으로 확인한다
            publish(publisher, msg.fmsAssignment(taskId, "AGV-B02").with("reason", "MANUAL"));
            String reassigned = tasks.poll(10, TimeUnit.SECONDS);
            assertThat(reassigned).as("배정 알림").isNotNull();
            assertThat((String) JsonPath.read(reassigned, "$.assignment.reason")).isEqualTo("MANUAL");
            assertThat((String) JsonPath.read(reassigned, "$.assignment.agv_id")).isEqualTo("AGV-B02");
        } finally {
            publisher.disconnect();
            publisher.close();
            session.disconnect();
            client.logout(); // ADMIN 세션은 하나뿐: 다음 테스트가 다시 로그인할 수 있게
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
