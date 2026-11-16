package com.sfaas3.team3.fms.mqtt.adapter;

import com.sfaas3.team3.fms.mqtt.MessageBus;
import com.sfaas3.team3.fms.mqtt.TopicMatcher;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.eclipse.paho.client.mqttv3.IMqttDeliveryToken;
import org.eclipse.paho.client.mqttv3.IMqttToken;
import org.eclipse.paho.client.mqttv3.MqttAsyncClient;
import org.eclipse.paho.client.mqttv3.MqttCallbackExtended;
import org.eclipse.paho.client.mqttv3.MqttConnectOptions;
import org.eclipse.paho.client.mqttv3.MqttException;
import org.eclipse.paho.client.mqttv3.MqttMessage;
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Eclipse Paho(MQTT 3.1.1) 기반 {@link MessageBus}. Mosquitto 등 표준 브로커 대상.
 *
 * <ul>
 *   <li>QoS 1 고정, retained=false(명령/이벤트). 상태 retained 는 이 FMS 의 책임이 아니다.
 *   <li>영속 세션: 기본은 cleanSession=false + 고정 clientId({@link Config#cleanSession()} 로 바꿀 수 있고,
 *       운영 FMS 는 바꾸지 않는다). 재연결 시 구독을 다시 건다.
 *   <li>LWT: 비정상 단절 시 브로커가 {@code lwtTopic} 에 "offline"(retained)을 발행.
 *       연결/정상 종료 시 "online"/"offline"을 직접 발행한다.
 *   <li>ACL 은 브로커 설정(fms/mosquitto/acl.conf) 몫. 거부된 구독은 SUBACK 실패로 예외가 난다.
 *   <li>publish 는 비동기(콜백 스레드에서 호출해도 교착하지 않는다). 핸들러 예외는 연결을 끊지 않도록
 *       삼키고 {@link #handlerErrors()} 로 센다.
 * </ul>
 *
 * <p>클라이언트 측 영속 저장은 메모리다(프로세스 재시작 시 미전달 QoS1 유실 가능 — 정본상 공장 상태
 * 재시작 복원은 MVP 제외).
 */
public class PahoMessageBus implements MessageBus, AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(PahoMessageBus.class);
    public static final int QOS = 1;

    /**
     * @param lwtTopic     null 이면 LWT/online 발행 없음
     * @param cleanSession false(기본)면 브로커가 세션·구독·못 받은 QoS1 메시지를 유지한다(운영 FMS). true 면 연결이
     *                     끊길 때 세션이 지워진다(1회용 시험 클라이언트용 — 오프라인 세션이 브로커에 남지 않는다).
     */
    public record Config(String serverUri, String clientId, String username, String password,
                         String lwtTopic, int keepAliveSeconds, int timeoutSeconds, boolean cleanSession) {
        /** cleanSession=false(영속 세션)로 만든다. */
        public Config(String serverUri, String clientId, String username, String password,
                      String lwtTopic, int keepAliveSeconds, int timeoutSeconds) {
            this(serverUri, clientId, username, password, lwtTopic, keepAliveSeconds, timeoutSeconds, false);
        }

        public static Config of(String serverUri, String clientId) {
            return new Config(serverUri, clientId, null, null, null, 10, 10, false);
        }

        public Config withCredentials(String user, String pass) {
            return new Config(serverUri, clientId, user, pass, lwtTopic, keepAliveSeconds, timeoutSeconds,
                    cleanSession);
        }

        public Config withLwt(String topic) {
            return new Config(serverUri, clientId, username, password, topic, keepAliveSeconds, timeoutSeconds,
                    cleanSession);
        }

        public Config withCleanSession(boolean clean) {
            return new Config(serverUri, clientId, username, password, lwtTopic, keepAliveSeconds, timeoutSeconds,
                    clean);
        }
    }

    private record Sub(String filter, Handler handler) {}

    private final Config cfg;
    private final MqttAsyncClient client;
    private final List<Sub> subs = new CopyOnWriteArrayList<>();
    private final AtomicInteger handlerErrors = new AtomicInteger();
    private final AtomicInteger publishFailures = new AtomicInteger();

    public PahoMessageBus(Config cfg) throws MqttException {
        this.cfg = cfg;
        this.client = new MqttAsyncClient(cfg.serverUri(), cfg.clientId(), new MemoryPersistence());
        this.client.setCallback(new MqttCallbackExtended() {
            @Override
            public void connectComplete(boolean reconnect, String serverUri) {
                if (reconnect) { // 자동 재연결 후 구독/온라인 표시 복구
                    resubscribeAll();
                    publishOnline();
                }
            }

            @Override
            public void connectionLost(Throwable cause) {
                LOG.warn("MQTT connection lost: {}", String.valueOf(cause));
            }

            @Override
            public void messageArrived(String topic, MqttMessage message) {
                dispatch(topic, new String(message.getPayload(), StandardCharsets.UTF_8));
            }

            @Override
            public void deliveryComplete(IMqttDeliveryToken token) { }
        });
    }

    /** 브로커에 연결하고(영속 세션) 등록된 구독을 건다. 실패하면 예외. */
    public void connect() throws MqttException {
        MqttConnectOptions o = new MqttConnectOptions();
        o.setCleanSession(cfg.cleanSession());
        o.setAutomaticReconnect(true);
        o.setKeepAliveInterval(cfg.keepAliveSeconds());
        o.setConnectionTimeout(cfg.timeoutSeconds());
        o.setMqttVersion(MqttConnectOptions.MQTT_VERSION_3_1_1);
        if (cfg.username() != null) {
            o.setUserName(cfg.username());
            o.setPassword(cfg.password().toCharArray());
        }
        if (cfg.lwtTopic() != null) {
            o.setWill(cfg.lwtTopic(), "offline".getBytes(StandardCharsets.UTF_8), QOS, true);
        }
        client.connect(o).waitForCompletion(cfg.timeoutSeconds() * 1000L);
        resubscribeAll();
        publishOnline();
    }

    private void publishOnline() {
        if (cfg.lwtTopic() != null) {
            send(cfg.lwtTopic(), "online", true);
        }
    }

    private void resubscribeAll() {
        for (Sub s : subs) {
            subscribeOnBroker(s.filter());
        }
    }

    private void subscribeOnBroker(String filter) {
        try {
            IMqttToken t = client.subscribe(filter, QOS);
            t.waitForCompletion(cfg.timeoutSeconds() * 1000L);
            int[] granted = t.getGrantedQos();
            if (granted != null && granted.length > 0 && granted[0] == 0x80) {
                throw new IllegalStateException("구독 거부(ACL?): " + filter);
            }
        } catch (MqttException e) {
            throw new IllegalStateException("구독 실패: " + filter + " — " + e.getMessage(), e);
        }
    }

    @Override
    public void subscribe(String filter, Handler handler) {
        subs.add(new Sub(filter, handler));
        if (client.isConnected()) {
            subscribeOnBroker(filter);
        }
    }

    @Override
    public void publish(String topic, String payload) {
        send(topic, payload, false);
    }

    private void send(String topic, String payload, boolean retained) {
        try {
            MqttMessage m = new MqttMessage(payload.getBytes(StandardCharsets.UTF_8));
            m.setQos(QOS);
            m.setRetained(retained);
            client.publish(topic, m, null, new org.eclipse.paho.client.mqttv3.IMqttActionListener() {
                @Override
                public void onSuccess(IMqttToken asyncActionToken) { }

                @Override
                public void onFailure(IMqttToken asyncActionToken, Throwable exception) {
                    publishFailures.incrementAndGet();
                    LOG.warn("MQTT publish failed on {}: {}", topic, String.valueOf(exception));
                }
            });
        } catch (MqttException e) {
            publishFailures.incrementAndGet();
            LOG.warn("MQTT publish error on {}: {}", topic, e.getMessage());
        }
    }

    private void dispatch(String topic, String payload) {
        for (Sub s : subs) {
            if (TopicMatcher.matches(s.filter(), topic)) {
                try {
                    s.handler().onMessage(topic, payload);
                } catch (RuntimeException e) { // 던지면 Paho 가 연결을 닫는다
                    handlerErrors.incrementAndGet();
                    LOG.error("handler error on {}", topic, e);
                }
            }
        }
    }

    public boolean isConnected() {
        return client.isConnected();
    }

    public int handlerErrors() {
        return handlerErrors.get();
    }

    public int publishFailures() {
        return publishFailures.get();
    }

    /** 세션은 유지한 채 정상 종료(DISCONNECT 전송). 정상 종료이므로 LWT 는 발행되지 않아 offline 을 직접 보낸다. */
    public void disconnect() throws MqttException {
        if (cfg.lwtTopic() != null && client.isConnected()) {
            try {
                client.publish(cfg.lwtTopic(), "offline".getBytes(StandardCharsets.UTF_8), QOS, true)
                        .waitForCompletion(cfg.timeoutSeconds() * 1000L);
            } catch (MqttException ignored) {
                // best effort
            }
        }
        if (client.isConnected()) {
            client.disconnect().waitForCompletion(cfg.timeoutSeconds() * 1000L);
        }
    }

    /** 테스트용: DISCONNECT 없이 소켓을 끊어 브로커가 LWT 를 발행하게 한다. */
    public void killConnection() throws MqttException {
        client.disconnectForcibly(0, 0, false);
    }

    @Override
    public void close() throws MqttException {
        disconnect();
        client.close();
    }
}
