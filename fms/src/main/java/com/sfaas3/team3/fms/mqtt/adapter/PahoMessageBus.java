package com.sfaas3.team3.fms.mqtt.adapter;

import com.sfaas3.team3.fms.mqtt.MessageBus;
import com.sfaas3.team3.fms.mqtt.TopicMatcher;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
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
    /** Paho 기본값은 10이라, 계획 하나가 task 를 한꺼번에 발행하면(17건 이상) 11번째부터 거절된다. */
    public static final int DEFAULT_MAX_INFLIGHT = 1000;
    /** 보내는 중인 메시지가 한도에 닿았을 때 다시 시도하는 간격. */
    static final long RETRY_DELAY_MS = 100;
    /** 대기열 기본 상한. 넘치면 가장 오래된 메시지를 버리고 새 것을 넣는다(브로커가 오래 막힌 경우). */
    public static final int DEFAULT_MAX_BACKLOG = 10_000;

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
    private final AtomicInteger publishRetries = new AtomicInteger();
    private final AtomicInteger droppedPublishes = new AtomicInteger();
    private int maxInflight = DEFAULT_MAX_INFLIGHT;
    private int maxBacklog = DEFAULT_MAX_BACKLOG;

    /** 한도에 막혀 못 보낸 메시지. 순서를 지키려고 앞이 남아 있으면 뒤도 여기에 쌓는다. */
    private record Pending(String topic, String payload, boolean retained) {}

    private final Deque<Pending> backlog = new ArrayDeque<>(); // backlog 자체를 잠금으로 쓴다
    private ScheduledExecutorService retrier; // 처음 필요할 때 만든다
    private boolean retryScheduled;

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

    /** 못 나간 메시지를 쌓아 둘 최대 개수(기본 {@link #DEFAULT_MAX_BACKLOG}). 넘치면 가장 오래된 것부터 버린다. */
    public PahoMessageBus maxBacklog(int n) {
        if (n < 1) {
            throw new IllegalArgumentException("maxBacklog must be >= 1: " + n);
        }
        synchronized (backlog) {
            this.maxBacklog = n;
        }
        return this;
    }

    /** connect() 전에 부른다. 동시에 응답을 기다릴 수 있는 발행 수(기본 {@link #DEFAULT_MAX_INFLIGHT}). */
    public PahoMessageBus maxInflight(int n) {
        if (n < 1) {
            throw new IllegalArgumentException("maxInflight must be >= 1: " + n);
        }
        this.maxInflight = n;
        return this;
    }

    /** 브로커에 연결하고(영속 세션) 등록된 구독을 건다. 실패하면 예외. */
    public void connect() throws MqttException {
        MqttConnectOptions o = new MqttConnectOptions();
        o.setCleanSession(cfg.cleanSession());
        o.setAutomaticReconnect(true);
        o.setKeepAliveInterval(cfg.keepAliveSeconds());
        o.setConnectionTimeout(cfg.timeoutSeconds());
        o.setMaxInflight(maxInflight);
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
        Pending p = new Pending(topic, payload, retained);
        synchronized (backlog) {
            if (!backlog.isEmpty()) { // 앞선 메시지가 아직 못 나갔으면 순서를 지키려고 뒤에 선다
                enqueue(p);
                return;
            }
            if (!trySend(p)) {
                enqueue(p);
            }
        }
    }

    /** backlog 잠금을 잡은 채 부른다. */
    private void enqueue(Pending p) {
        while (backlog.size() >= maxBacklog) { // 가장 오래된 것을 버리고 새 것을 넣는다
            Pending old = backlog.pollFirst();
            droppedPublishes.incrementAndGet();
            LOG.warn("MQTT publish dropped (oldest) on {}: backlog full ({})", old.topic(), maxBacklog);
        }
        backlog.addLast(p);
        scheduleRetry();
    }

    private void scheduleRetry() {
        if (retryScheduled) {
            return;
        }
        if (retrier == null) {
            retrier = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "fms-mqtt-publish-retry");
                t.setDaemon(true);
                return t;
            });
        }
        retryScheduled = true;
        try {
            retrier.schedule(this::drainBacklog, RETRY_DELAY_MS, TimeUnit.MILLISECONDS);
        } catch (java.util.concurrent.RejectedExecutionException e) { // close() 뒤
            retryScheduled = false;
        }
    }

    /** 전송이 끝나 자리가 나면 기다리는 메시지가 있을 때만 바로 비운다(콜백 스레드를 막지 않으려고 별도 스레드에서). */
    private void kickBacklog() {
        synchronized (backlog) {
            if (backlog.isEmpty() || retrier == null) {
                return;
            }
            try {
                retrier.execute(this::drainBacklog);
            } catch (java.util.concurrent.RejectedExecutionException e) { // close() 뒤
                // 버린다
            }
        }
    }

    private void drainBacklog() {
        synchronized (backlog) {
            retryScheduled = false;
            while (!backlog.isEmpty()) {
                if (!trySend(backlog.peekFirst())) {
                    scheduleRetry();
                    return;
                }
                backlog.pollFirst();
            }
        }
    }

    /**
     * @return false 면 보내는 중인 메시지가 한도에 닿아 거절된 것이라 나중에 다시 보내야 한다.
     *         true 면 보냈거나(응답은 비동기), 다시 해도 소용없는 실패로 세어 버린 것이다.
     */
    private boolean trySend(Pending p) {
        try {
            MqttMessage m = new MqttMessage(p.payload().getBytes(StandardCharsets.UTF_8));
            m.setQos(QOS);
            m.setRetained(p.retained());
            client.publish(p.topic(), m, null, new org.eclipse.paho.client.mqttv3.IMqttActionListener() {
                @Override
                public void onSuccess(IMqttToken asyncActionToken) {
                    kickBacklog(); // 자리가 났으니 기다리던 것을 바로 보낸다
                }

                @Override
                public void onFailure(IMqttToken asyncActionToken, Throwable exception) {
                    publishFailures.incrementAndGet();
                    LOG.warn("MQTT publish failed on {}: {}", p.topic(), String.valueOf(exception));
                    kickBacklog();
                }
            });
            return true;
        } catch (MqttException e) {
            if (e.getReasonCode() == MqttException.REASON_CODE_MAX_INFLIGHT) {
                publishRetries.incrementAndGet();
                return false;
            }
            publishFailures.incrementAndGet();
            LOG.warn("MQTT publish error on {}: {}", p.topic(), e.getMessage());
            return true;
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

    /** 한도에 막혀 뒤로 미뤘다가 다시 시도한 횟수(실패가 아니다). */
    public int publishRetries() {
        return publishRetries.get();
    }

    /** 대기열이 가득 차서 가장 오래된 것부터 버린 메시지 수. */
    public int droppedPublishes() {
        return droppedPublishes.get();
    }

    /** 아직 못 나간 메시지 수. */
    public int pendingPublishes() {
        synchronized (backlog) {
            return backlog.size();
        }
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
        if (retrier != null) {
            retrier.shutdownNow();
        }
        disconnect();
        client.close();
    }
}
