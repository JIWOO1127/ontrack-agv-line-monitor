package com.sfaas3.team3.plan.mqtt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sfaas3.team3.tracking.support.RequiresDocker;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.eclipse.paho.client.mqttv3.MqttClient;
import org.eclipse.paho.client.mqttv3.MqttConnectOptions;
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.MountableFile;

/**
 * 실제 Mosquitto 2.0.22(compose.yml과 같은 태그)로 발행 구현을 확인한다. 자동 테스트의 서비스 시험은 가짜 발행기를 쓴다.
 */
@Testcontainers
@RequiresDocker
class PahoMessagePublisherTest {

    static final String TOPIC = "ontrack/v1/plan/released";

    @Container
    static final GenericContainer<?> MQTT = new GenericContainer<>("eclipse-mosquitto:2.0.22")
            .withExposedPorts(1883)
            .withCopyFileToContainer(
                    MountableFile.forHostPath(Path.of("..", "infra", "mosquitto", "mosquitto.conf")),
                    "/mosquitto/config/mosquitto.conf");

    static String url() {
        return "tcp://" + MQTT.getHost() + ":" + MQTT.getMappedPort(1883);
    }

    static PahoMessagePublisher connected(String clientId, Duration ackTimeout) throws Exception {
        PahoMessagePublisher p = new PahoMessagePublisher(url(), clientId, ackTimeout);
        p.start();
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (!p.isConnected() && System.nanoTime() < until) {
            Thread.sleep(50);
        }
        assertThat(p.isConnected()).isTrue();
        return p;
    }

    @Test
    void retained로_보낸_메시지를_나중에_붙은_구독자가_받는다() throws Exception {
        try (PahoMessagePublisher publisher = connected("ontrack-pub-test1", Duration.ofSeconds(5))) {
            publisher.publish(TOPIC, "{\"plan_id\":\"P1\"}".getBytes(StandardCharsets.UTF_8), 1, true);
        }

        BlockingQueue<String> got = new LinkedBlockingQueue<>();
        MqttClient late = new MqttClient(url(), "late-subscriber", new MemoryPersistence());
        late.connect();
        late.subscribe(TOPIC, 1, (topic, msg) -> {
            if (msg.isRetained()) {
                got.add(new String(msg.getPayload(), StandardCharsets.UTF_8));
            }
        });
        assertThat(got.poll(10, TimeUnit.SECONDS)).isEqualTo("{\"plan_id\":\"P1\"}");
        late.disconnect();
        late.close();
    }

    @Test
    void 구독_연결과_다른_client_id를_쓰므로_같은_서버의_구독이_끊기지_않는다() throws Exception {
        MqttClient subscriber = new MqttClient(url(), "ontrack-1", new MemoryPersistence());
        MqttConnectOptions options = new MqttConnectOptions();
        subscriber.connect(options);
        try (PahoMessagePublisher publisher = connected("ontrack-pub-1", Duration.ofSeconds(5))) {
            publisher.publish(TOPIC, "{}".getBytes(StandardCharsets.UTF_8), 1, true);
            assertThat(subscriber.isConnected()).isTrue();
            assertThat(publisher.clientId()).isEqualTo("ontrack-pub-1");
        } finally {
            subscriber.disconnect();
            subscriber.close();
        }
    }

    @Test
    void 연결이_없으면_보내기_전에_NOT_SENT로_실패한다() throws Exception {
        // 아무것도 듣지 않는 포트. 시작은 실패해도 앱은 뜨고, 발행만 실패한다
        try (PahoMessagePublisher publisher = new PahoMessagePublisher("tcp://127.0.0.1:1", "ontrack-pub-x",
                Duration.ofSeconds(1))) {
            publisher.start();
            assertThatThrownBy(() -> publisher.publish(TOPIC, "{}".getBytes(StandardCharsets.UTF_8), 1, true))
                    .isInstanceOf(PublishException.class)
                    .satisfies(e -> assertThat(((PublishException) e).kind()).isEqualTo(PublishException.Kind.NOT_SENT));
        }
    }

    @Test
    void 브로커가_PUBACK을_주지_않으면_시간_초과로_UNCONFIRMED다() throws Exception {
        try (PahoMessagePublisher publisher = connected("ontrack-pub-test2", Duration.ofMillis(800))) {
            var docker = MQTT.getDockerClient();
            docker.pauseContainerCmd(MQTT.getContainerId()).exec(); // TCP는 열린 채로 응답만 멈춘다
            try {
                assertThatThrownBy(() -> publisher.publish(TOPIC, "{}".getBytes(StandardCharsets.UTF_8), 1, true))
                        .isInstanceOf(PublishException.class)
                        .satisfies(e -> assertThat(((PublishException) e).kind())
                                .isEqualTo(PublishException.Kind.UNCONFIRMED));
            } finally {
                docker.unpauseContainerCmd(MQTT.getContainerId()).exec();
            }
        }
    }

    @Test
    void QoS나_빈_토픽이_틀리면_보내지_않는다() throws Exception {
        try (PahoMessagePublisher publisher = connected("ontrack-pub-test3", Duration.ofSeconds(5))) {
            assertThatThrownBy(() -> publisher.publish("", new byte[] {1}, 1, true))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> publisher.publish(TOPIC, new byte[] {1}, 3, true))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }
}
