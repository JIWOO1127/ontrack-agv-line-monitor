package com.sfaas3.team3.tracking.mqtt;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import org.eclipse.paho.client.mqttv3.IMqttDeliveryToken;
import org.eclipse.paho.client.mqttv3.MqttCallbackExtended;
import org.eclipse.paho.client.mqttv3.MqttClient;
import org.eclipse.paho.client.mqttv3.MqttConnectOptions;
import org.eclipse.paho.client.mqttv3.MqttException;
import org.eclipse.paho.client.mqttv3.MqttMessage;
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Eclipse Paho(MQTT 3.1.1) 구독 구현 (decision D-004).
 * - 지속 세션(cleanSession=false): 서버가 잠깐 꺼져 있던 동안의 QoS 1 메시지를 브로커가 모아 두었다가 다시 보낸다.
 *   현재값 토픽은 QoS 0 으로 구독해(MqttSettings.qosFor, T3-106) 브로커가 쌓지 않는다. 1초마다 다시 오는 값이라 잃는 것이 없고,
 *   쌓이면 브로커 대기열을 채워 한 번만 오는 사건까지 버려지게 한다(T3-73 2차 측정).
 *   다시 온 메시지의 중복은 TrackingService가 msg_id로 막는다 (decision D-044).
 * - 첫 연결이 실패해도 앱은 뜨고, 뒤에서 다시 시도한다. 연결된 뒤 끊기면 Paho 자동 재연결을 쓴다.
 * - 구독이 성공한 뒤(처음·다시 붙은 뒤)에 SubscriptionListener.subscribed 를, 끊기면 connectionLost 를 부른다 (T3-73).
 */
public class PahoMessageSubscriber implements MessageSubscriber {

    private static final Logger log = LoggerFactory.getLogger(PahoMessageSubscriber.class);
    /** 첫 연결 실패 시 다시 시도하는 간격 */
    private static final long RETRY_SECONDS = 5;

    private final MqttSettings settings;
    private final boolean cleanSession;
    // 연결·구독은 이 스레드에서 한다. Paho 콜백 스레드에서 막히는 호출을 하지 않기 위해서다
    private final ScheduledExecutorService connector = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "mqtt-connect");
        thread.setDaemon(true);
        return thread;
    });
    private volatile MqttClient client;
    private volatile List<String> topicFilters = List.of();
    private volatile SubscriptionListener listener = reconnect -> { };

    /** 처리용 연결: 지속 세션(cleanSession=false, 위 설명) */
    public PahoMessageSubscriber(MqttSettings settings) {
        this(settings, false);
    }

    /**
     * @param cleanSession true 면 끊긴 동안 브로커가 세션을 남기지 않는다. 브로커 $SYS 감시 연결(#7)이 쓴다:
     *                     $SYS 는 구독할 때마다 retain 값으로 현재 값이 오므로 쌓아 둘 것이 없다
     */
    public PahoMessageSubscriber(MqttSettings settings, boolean cleanSession) {
        this.settings = settings;
        this.cleanSession = cleanSession;
    }

    @Override
    public void subscribe(List<String> topicFilters, BiConsumer<String, String> handler) {
        subscribe(topicFilters, handler, reconnect -> { });
    }

    @Override
    public void subscribe(List<String> topicFilters, BiConsumer<String, String> handler,
                          SubscriptionListener listener) {
        this.topicFilters = List.copyOf(topicFilters);
        this.listener = listener;
        try {
            client = new MqttClient(settings.url(), settings.clientId(), new MemoryPersistence());
        } catch (MqttException e) {
            throw new IllegalStateException("MQTT 클라이언트를 만들 수 없다: " + settings.url(), e);
        }
        client.setCallback(new MqttCallbackExtended() {
            @Override
            public void connectComplete(boolean reconnect, String serverUri) {
                log.info("MQTT 연결 {} reconnect={} client_id={}", serverUri, reconnect, settings.clientId());
                connector.execute(() -> subscribeAll(reconnect));
            }

            @Override
            public void connectionLost(Throwable cause) {
                log.warn("MQTT 연결 끊김, 자동 재연결 대기: {} client_id={}", cause.toString(), settings.clientId());
                notifyListener(() -> listener.connectionLost());
            }

            @Override
            public void messageArrived(String topic, MqttMessage message) {
                // 여기서 예외가 밖으로 나가면 Paho가 연결을 끊는다. 메시지 하나의 실패로 구독이 멈추지 않게 잡는다
                try {
                    handler.accept(topic, new String(message.getPayload(), StandardCharsets.UTF_8));
                } catch (RuntimeException e) {
                    log.error("메시지 처리 실패 topic={} client_id={}", topic, settings.clientId(), e);
                }
            }

            @Override
            public void deliveryComplete(IMqttDeliveryToken token) {
                // 구독만 하므로 쓰지 않는다
            }
        });
        connector.execute(this::connect);
    }

    private void connect() {
        MqttConnectOptions options = new MqttConnectOptions();
        options.setCleanSession(cleanSession); // 처리용은 false = 지속 세션 (위 설명)
        options.setAutomaticReconnect(true);  // 연결된 뒤 끊기면 Paho가 다시 붙는다
        options.setMqttVersion(MqttConnectOptions.MQTT_VERSION_3_1_1);
        try {
            client.connect(options);
        } catch (MqttException e) {
            log.warn("MQTT 연결 실패 {} ({}초 뒤 다시): {} client_id={}", settings.url(), RETRY_SECONDS, e.toString(),
                    settings.clientId());
            connector.schedule(this::connect, RETRY_SECONDS, TimeUnit.SECONDS);
        }
    }

    /** connector 스레드에서: 구독하고, 브로커가 받아 주면(SUBACK) 알린다. 실패하면 알리지 않는다. */
    private void subscribeAll(boolean reconnect) {
        List<String> filters = topicFilters;
        int[] qos = new int[filters.size()];
        for (int i = 0; i < qos.length; i++) {
            qos[i] = settings.qosFor(filters.get(i));
        }
        try {
            client.subscribe(filters.toArray(String[]::new), qos); // SUBACK 을 기다린다
            log.info("MQTT 구독 {} qos={} client_id={}", filters, Arrays.toString(qos), settings.clientId());
        } catch (MqttException e) {
            log.error("MQTT 구독 실패 {} client_id={}", topicFilters, settings.clientId(), e);
            return;
        }
        notifyListener(() -> listener.subscribed(reconnect));
    }

    /** 알림 받는 쪽의 예외가 연결·구독 스레드를 멈추지 않게 한다. */
    private static void notifyListener(Runnable call) {
        try {
            call.run();
        } catch (RuntimeException e) {
            log.error("구독 상태 알림 처리 실패", e);
        }
    }

    @Override
    public void close() {
        connector.shutdownNow();
        MqttClient current = client;
        if (current == null) {
            return;
        }
        try {
            if (current.isConnected()) {
                current.disconnect();
            }
            current.close();
        } catch (MqttException e) {
            log.warn("MQTT 닫기 실패: {} client_id={}", e.toString(), settings.clientId());
        }
    }
}
