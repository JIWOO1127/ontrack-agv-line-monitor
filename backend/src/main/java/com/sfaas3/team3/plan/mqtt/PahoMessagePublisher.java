package com.sfaas3.team3.plan.mqtt;

import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.eclipse.paho.client.mqttv3.MqttClient;
import org.eclipse.paho.client.mqttv3.MqttConnectOptions;
import org.eclipse.paho.client.mqttv3.MqttException;
import org.eclipse.paho.client.mqttv3.MqttMessage;
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Eclipse Paho 발행 구현. M8 구독(tracking/mqtt/PahoMessageSubscriber, client_id ontrack-N)과 다른 client_id
 * (ontrack-pub-N)로 따로 연결한다. 같은 client_id로 두 번째 연결을 만들면 브로커가 앞 연결을 끊기 때문이다.
 *
 * <ul>
 *   <li>cleanSession=true: 이 연결은 구독하지 않는다. 시간 초과로 남은 전송은 재연결 때 버리고, 사용자가 다시 발행한다.</li>
 *   <li>첫 연결이 실패해도 앱은 뜨고 뒤에서 다시 시도한다. 연결된 뒤 끊기면 Paho 자동 재연결을 쓴다.</li>
 *   <li>연결이 없을 때 발행하면 기다리지 않고 바로 NOT_SENT로 실패한다.</li>
 * </ul>
 */
public class PahoMessagePublisher implements MessagePublisher, AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(PahoMessagePublisher.class);
    private static final long RETRY_SECONDS = 5;

    private final String url;
    private final String clientId;
    private final Duration ackTimeout;
    private final ScheduledExecutorService connector = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "mqtt-publish-connect");
        thread.setDaemon(true);
        return thread;
    });
    private volatile MqttClient client;

    /**
     * @param ackTimeout PUBACK을 기다리는 시간. 넘으면 UNCONFIRMED
     */
    public PahoMessagePublisher(String url, String clientId, Duration ackTimeout) {
        this.url = url;
        this.clientId = clientId;
        this.ackTimeout = ackTimeout;
    }

    /** 뒤에서 연결을 시작한다. 실패해도 예외를 던지지 않는다. */
    public void start() {
        try {
            client = new MqttClient(url, clientId, new MemoryPersistence());
            client.setTimeToWait(ackTimeout.toMillis());
        } catch (MqttException e) {
            throw new IllegalStateException("MQTT 발행 클라이언트를 만들 수 없다: " + url, e);
        }
        connector.execute(this::connect);
    }

    private void connect() {
        MqttClient c = client;
        if (c == null || c.isConnected()) {
            return;
        }
        MqttConnectOptions options = new MqttConnectOptions();
        options.setCleanSession(true);
        options.setAutomaticReconnect(true);
        options.setConnectionTimeout(10);
        try {
            c.connect(options);
            log.info("MQTT 발행 연결 {} client_id={}", url, clientId);
        } catch (MqttException e) {
            log.warn("MQTT 발행 연결 실패, {}초 뒤 다시 시도: {}", RETRY_SECONDS, e.toString());
            if (!connector.isShutdown()) {
                connector.schedule(this::connect, RETRY_SECONDS, TimeUnit.SECONDS);
            }
        }
    }

    @Override
    public boolean isConnected() {
        MqttClient c = client;
        return c != null && c.isConnected();
    }

    public String clientId() {
        return clientId;
    }

    @Override
    public void publish(String topic, byte[] payload, int qos, boolean retained) {
        if (topic == null || topic.isEmpty() || qos < 0 || qos > 2 || payload == null) {
            throw new IllegalArgumentException("토픽·QoS·본문이 올바르지 않다");
        }
        MqttClient c = client;
        if (c == null || !c.isConnected()) {
            throw new PublishException(PublishException.Kind.NOT_SENT, "MQTT 브로커에 연결되어 있지 않다");
        }
        MqttMessage message = new MqttMessage(payload);
        message.setQos(qos);
        message.setRetained(retained);
        try {
            c.publish(topic, message); // QoS 1: PUBACK까지 기다린다(최대 timeToWait)
        } catch (MqttException e) {
            throw new PublishException(kindOf(e), "MQTT 발행 실패: " + e.getReasonCode(), e);
        }
    }

    /** 보내기 전에 거절된 경우만 NOT_SENT. 그 밖(시간 초과, 보내는 중 끊김)은 브로커 수신 여부를 알 수 없다 */
    static PublishException.Kind kindOf(MqttException e) {
        return switch (e.getReasonCode()) {
            case MqttException.REASON_CODE_CLIENT_NOT_CONNECTED,
                 MqttException.REASON_CODE_CLIENT_DISCONNECTING,
                 MqttException.REASON_CODE_CLIENT_CLOSED,
                 MqttException.REASON_CODE_MAX_INFLIGHT -> PublishException.Kind.NOT_SENT;
            default -> PublishException.Kind.UNCONFIRMED;
        };
    }

    @Override
    public void close() {
        connector.shutdownNow();
        MqttClient c = client;
        if (c == null) {
            return;
        }
        try {
            if (c.isConnected()) {
                c.disconnect(1000);
            }
        } catch (MqttException e) {
            log.debug("MQTT 발행 연결 끊기 실패: {}", e.toString());
        }
        try {
            c.close(true);
        } catch (MqttException e) {
            log.debug("MQTT 발행 클라이언트 닫기 실패: {}", e.toString());
        }
    }
}
