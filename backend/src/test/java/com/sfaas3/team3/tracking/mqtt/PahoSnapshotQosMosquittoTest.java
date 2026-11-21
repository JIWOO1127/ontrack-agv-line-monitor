package com.sfaas3.team3.tracking.mqtt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.sfaas3.team3.tracking.support.RequiresDocker;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import org.eclipse.paho.client.mqttv3.MqttClient;
import org.eclipse.paho.client.mqttv3.MqttConnectOptions;
import org.eclipse.paho.client.mqttv3.MqttException;
import org.eclipse.paho.client.mqttv3.MqttMessage;
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * T3-106: 진짜 Mosquitto 로 "백엔드가 꺼진 동안"을 만든다. 대기열 상한을 일부러 작게(100) 둔 브로커에서
 * 현재값 500건과 사건 5건을 보낸 뒤 같은 client_id(영속 세션)로 다시 붙는다.
 * <ul>
 *   <li>현재값 QoS 0: 브로커가 현재값을 쌓지 않으므로 대기열이 차지 않고 사건 5건이 모두 온다.</li>
 *   <li>현재값 QoS 1(예전 동작): 현재값이 대기열을 채워 뒤에 보낸 사건이 버려진다(T3-73 2차 측정과 같은 현상).</li>
 * </ul>
 */
@Testcontainers
@RequiresDocker
class PahoSnapshotQosMosquittoTest {

    private static final String DATA = "ontrack/v1/equip/+/data";
    private static final String EVENT = "ontrack/v1/vehicle/event";
    private static final List<String> TOPICS = List.of(DATA, EVENT);
    private static final int SNAPSHOTS = 500;
    private static final int EVENTS = 5;

    @Container
    static final GenericContainer<?> MQTT = new GenericContainer<>("eclipse-mosquitto:2.0.22")
            .withExposedPorts(1883)
            .withCopyToContainer(Transferable.of("""
                    listener 1883
                    allow_anonymous true
                    log_dest stdout
                    max_queued_messages 100
                    """), "/mosquitto/config/mosquitto.conf")
            .waitingFor(Wait.forLogMessage(".*running.*", 1));

    private PahoMessageSubscriber subscriber;
    private MqttClient publisher;

    @AfterEach
    void tearDown() throws MqttException {
        if (subscriber != null) {
            subscriber.close();
        }
        if (publisher != null && publisher.isConnected()) {
            publisher.disconnect();
            publisher.close();
        }
    }

    @Test
    void withSnapshotQosZeroEveryEventSentWhileOfflineArrives() throws Exception {
        List<String> received = runOfflineScenario("ontrack-qos0", 0);

        assertThat(received.stream().filter(EVENT::equals)).hasSize(EVENTS);
        assertThat(received.stream().filter(t -> t.endsWith("/data"))).isEmpty(); // 꺼진 동안의 현재값은 쌓지 않았다
    }

    @Test
    void withSnapshotQosOneEventsSentAfterTheQueueFilledAreDropped() throws Exception {
        List<String> received = runOfflineScenario("ontrack-qos1", 1);

        assertThat(received.stream().filter(EVENT::equals).count()).isLessThan(EVENTS);
    }

    /** 구독 → 끊기 → 현재값 500건·사건 5건 발행 → 같은 client_id 로 다시 구독 → 받은 토픽 목록. */
    private List<String> runOfflineScenario(String clientId, int snapshotQos) throws Exception {
        String url = "tcp://" + MQTT.getHost() + ":" + MQTT.getMappedPort(1883);
        MqttSettings settings = new MqttSettings(url, clientId, 1, snapshotQos, Set.of(DATA));

        // 1) 한 번 붙어 영속 세션과 구독을 만든다
        List<String> first = new CopyOnWriteArrayList<>();
        CopyOnWriteArrayList<Boolean> subscribed = new CopyOnWriteArrayList<>();
        subscriber = new PahoMessageSubscriber(settings);
        subscriber.subscribe(TOPICS, (t, p) -> first.add(t), reconnect -> subscribed.add(reconnect));
        await().atMost(Duration.ofSeconds(15)).until(() -> !subscribed.isEmpty());
        subscriber.close(); // 백엔드 꺼짐(세션은 브로커에 남는다)
        subscriber = null;

        // 2) 꺼진 동안: 현재값을 먼저 많이, 사건은 뒤에
        publisher = new MqttClient(url, clientId + "-pub", new MemoryPersistence());
        MqttConnectOptions options = new MqttConnectOptions();
        // 동기 발행을 빠르게 이어 보내면 Paho 기본 inflight(10)에서 "Too many publishes in progress"가
        // 가끔 난다(완료 처리와 카운트 감소 사이 경합). FMS 운영 설정(#78, 1000)과 같게 둔다
        options.setMaxInflight(1000);
        publisher.connect(options);
        for (int i = 0; i < SNAPSHOTS; i++) {
            publish("ontrack/v1/equip/S1-PLC1/data", "{\"msg_id\":\"d-" + i + "\"}");
        }
        for (int i = 0; i < EVENTS; i++) {
            publish(EVENT, "{\"msg_id\":\"e-" + i + "\"}");
        }

        // 3) 다시 켬: 같은 client_id, 영속 세션
        List<String> received = new CopyOnWriteArrayList<>();
        CopyOnWriteArrayList<Boolean> again = new CopyOnWriteArrayList<>();
        subscriber = new PahoMessageSubscriber(settings);
        subscriber.subscribe(TOPICS, (t, p) -> received.add(t), reconnect -> again.add(reconnect));
        await().atMost(Duration.ofSeconds(15)).until(() -> !again.isEmpty());
        Thread.sleep(3_000); // 쌓여 있던 것이 다 넘어올 시간
        return received;
    }

    private void publish(String topic, String payload) throws MqttException {
        MqttMessage m = new MqttMessage(payload.getBytes(StandardCharsets.UTF_8));
        m.setQos(1);
        try {
            publisher.publish(topic, m);
        } catch (MqttException e) { // 원인 코드를 보이게 한다
            throw new AssertionError("발행 실패 reason=" + e.getReasonCode() + " " + e + " cause=" + e.getCause(), e);
        }
    }
}
