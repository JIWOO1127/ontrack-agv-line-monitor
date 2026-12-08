package com.sfaas3.team3.tracking.mqtt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.sfaas3.team3.tracking.service.BrokerDropWatcher;
import com.sfaas3.team3.tracking.support.RequiresDocker;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.eclipse.paho.client.mqttv3.IMqttToken;
import org.eclipse.paho.client.mqttv3.MqttClient;
import org.eclipse.paho.client.mqttv3.MqttConnectOptions;
import org.eclipse.paho.client.mqttv3.MqttException;
import org.eclipse.paho.client.mqttv3.MqttMessage;
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.MountableFile;

/**
 * #7 PR4-c: 진짜 Mosquitto 2.0.22 로 $SYS dropped 감시를 확인한다. 설정은 테스트 리소스 mosquitto/broker-watch.conf
 * (대기열 5, $SYS 1초). 고정 sleep 없이 값이 올 때까지 기다린다. CI 가 느려서 상한은 넉넉히 둔다.
 */
@Testcontainers
@RequiresDocker
class BrokerDropWatcherMosquittoTest {

    /** 값이 올 때까지 기다리는 상한. $SYS 가 1초마다라 보통 몇 초 안에 끝난다 */
    private static final Duration WAIT_UP_TO = Duration.ofSeconds(60);
    private static final String WATCH_CLIENT_ID = "ontrack-sys-test";
    private static final int PUBLISHED = 20;
    private static final int QUEUE_LIMIT = 5; // broker-watch.conf max_queued_messages

    @Container
    static final GenericContainer<?> MQTT = new GenericContainer<>("eclipse-mosquitto:2.0.22")
            .withExposedPorts(1883)
            .withCopyFileToContainer(MountableFile.forClasspathResource("mosquitto/broker-watch.conf"),
                    "/mosquitto/config/mosquitto.conf")
            .waitingFor(Wait.forLogMessage(".*running.*", 1));

    private BrokerDropWatcher watcher;

    @AfterEach
    void tearDown() {
        if (watcher != null) {
            watcher.stop();
        }
    }

    private static String url() {
        return "tcp://" + MQTT.getHost() + ":" + MQTT.getMappedPort(1883);
    }

    @Test
    void countsDropsAfterTheStartingPointOnASeparateCleanSession() throws Exception {
        watcher = new BrokerDropWatcher(
                new PahoMessageSubscriber(new MqttSettings(url(), WATCH_CLIENT_ID, 0), true));
        watcher.start();

        // 1) 구독 직후 retain 값(0)은 시작점이다
        await().atMost(WAIT_UP_TO).until(() -> watcher.reading().last().equals("0"));
        assertThat(watcher.reading().increase()).isZero();

        // 2) 끊긴 영속 세션에 대기열 한도보다 많이 보내 브로커가 버리게 한다
        makeDrops();
        int expectedDrops = PUBLISHED - QUEUE_LIMIT; // 15 (임시 컨테이너에서 같은 방법으로 측정한 값과 같다)
        await().atMost(WAIT_UP_TO).until(() -> watcher.reading().increase() == expectedDrops);
        assertThat(watcher.reading().last()).isEqualTo(String.valueOf(expectedDrops));

        // 3) 감시 연결은 cleanSession=true 다: 닫은 뒤 같은 id 로 붙으면 브로커에 남은 세션이 없다
        watcher.stop();
        watcher = null;
        MqttClient probe = new MqttClient(url(), WATCH_CLIENT_ID, new MemoryPersistence());
        try {
            MqttConnectOptions options = new MqttConnectOptions();
            options.setCleanSession(false);
            IMqttToken token = probe.connectWithResult(options);
            assertThat(token.getSessionPresent()).isFalse();
        } finally {
            disconnect(probe);
        }
    }

    /** 영속 세션 클라이언트가 구독만 하고 끊는다 → 그 세션 앞으로 QoS 1 메시지를 PUBLISHED 건 보낸다 */
    private static void makeDrops() throws MqttException {
        MqttClient offline = new MqttClient(url(), "drop-target", new MemoryPersistence());
        MqttConnectOptions persistent = new MqttConnectOptions();
        persistent.setCleanSession(false);
        offline.connect(persistent);
        offline.subscribe("t/x", 1); // SUBACK 을 기다린다
        disconnect(offline);

        MqttClient publisher = new MqttClient(url(), "drop-publisher", new MemoryPersistence());
        publisher.connect();
        try {
            for (int i = 1; i <= PUBLISHED; i++) {
                MqttMessage message = new MqttMessage(String.valueOf(i).getBytes(StandardCharsets.UTF_8));
                message.setQos(1);
                publisher.publish("t/x", message); // PUBACK 을 기다린다
            }
        } finally {
            disconnect(publisher);
        }
    }

    private static void disconnect(MqttClient client) throws MqttException {
        if (client.isConnected()) {
            client.disconnect();
        }
        client.close();
    }
}
