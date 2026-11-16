package com.sfaas3.team3.tracking;

import static com.sfaas3.team3.tracking.support.TrackingDb.count;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.sfaas3.team3.tracking.config.TrackingRunner;
import com.sfaas3.team3.tracking.mqtt.MqttSettings;
import com.sfaas3.team3.tracking.mqtt.PahoMessageSubscriber;
import com.sfaas3.team3.tracking.repository.JdbcTrackingRepository;
import com.sfaas3.team3.tracking.service.TrackingService;
import com.sfaas3.team3.tracking.support.Messages;
import com.sfaas3.team3.tracking.support.Messages.Msg;
import com.sfaas3.team3.tracking.support.TestMasterData;
import com.sfaas3.team3.tracking.support.TrackingDb;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import org.eclipse.paho.client.mqttv3.MqttClient;
import org.eclipse.paho.client.mqttv3.MqttException;
import org.eclipse.paho.client.mqttv3.MqttMessage;
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import com.sfaas3.team3.tracking.support.RequiresDocker;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

/**
 * 끝까지 한 번: 진짜 Mosquitto(compose와 같은 이미지·설정 파일) → Paho 구독 → TrackingService → PostgreSQL.
 * 보내는 쪽은 재생기(Python) 대신 이 테스트가 fixture로 만든 메시지를 Paho로 보낸다 (decision D-046).
 */
@Testcontainers
@RequiresDocker
class MqttEndToEndTest {

    private static final String BODY = "PV5-261116-0001";
    private static final Duration WAIT = Duration.ofSeconds(15);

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

    private static JdbcTemplate jdbc;
    private final Messages msg = new Messages(Clock.systemUTC());
    private TrackingRunner runner;
    private MqttClient publisher;

    @BeforeAll
    static void migrate() {
        jdbc = TrackingDb.migrate(PG);
    }

    @AfterEach
    void tearDown() throws MqttException {
        if (runner != null) {
            runner.stop();
        }
        if (publisher != null) {
            publisher.disconnect();
            publisher.close();
        }
    }

    @Test
    void 진짜_브로커로_보낸_메시지가_DB까지_가고_같은_msg_id는_한_번만_저장된다() throws MqttException {
        String url = "tcp://" + MQTT.getHost() + ":" + MQTT.getMappedPort(1883);
        publisher = new MqttClient(url, "replay-test", new MemoryPersistence());
        publisher.connect();

        // 상태 토픽은 retained라서, 구독보다 먼저 보내도 새로 붙은 구독자가 마지막 상태를 받는다 (계약 1장)
        publish(msg.equipStatus("S1-PLC1", "RUN"), true);

        TrackingService service = new TrackingService(TestMasterData.basic(), Clock.systemUTC(),
                new JdbcTrackingRepository(jdbc), List.of());
        runner = new TrackingRunner(service, new PahoMessageSubscriber(new MqttSettings(url, "ontrack-test", 1)));
        runner.start();

        await().atMost(WAIT).until(() -> count(jdbc, "equipment_state") == 1);

        Msg register = msg.register(BODY, "CARGO");
        publish(register, false);
        publish(register, false); // QoS 1 재전송 흉내: 같은 msg_id
        publish(msg.step(BODY, "M1", "ARRIVE"), false);
        publish(msg.lineStatus("BF", "RUN", 1, 2), true);
        publish(msg.agvState("AGV-B01", 1), false);

        await().atMost(WAIT).until(() -> count(jdbc, "work_order_step") == 1
                && count(jdbc, "line_state") == 1 && count(jdbc, "agv_state") == 1);
        assertThat(count(jdbc, "work_order")).isEqualTo(1);
        assertThat(count(jdbc, "work_order_event")).isEqualTo(2); // 등록 1 + ARRIVE 1
    }

    private void publish(Msg m, boolean retained) throws MqttException {
        MqttMessage message = new MqttMessage(m.json().getBytes(StandardCharsets.UTF_8));
        message.setQos(1);
        message.setRetained(retained);
        publisher.publish(m.topic(), message);
    }
}
