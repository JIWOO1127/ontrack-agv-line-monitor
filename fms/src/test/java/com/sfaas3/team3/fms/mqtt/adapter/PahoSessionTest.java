package com.sfaas3.team3.fms.mqtt.adapter;

import static com.sfaas3.team3.fms.mqtt.BrokerSupport.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sfaas3.team3.fms.mqtt.BrokerSupport;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * `PahoMessageBus.Config.cleanSession`: 운영 FMS 의 기본(영속 세션)은 그대로이고, 시험용 클라이언트만 1회용 세션을 쓸 수 있다.
 * 브로커는 항상 새로 띄운 임베디드 Moquette 다(환경변수 FMS_MQTT_URL 의 외부 브로커를 쓰지 않는다: 세션 상태를 다루는 시험이라
 * 공유 브로커에 오프라인 세션을 남기면 안 된다).
 */
class PahoSessionTest {
    static BrokerSupport broker;

    @BeforeAll
    static void start() throws Exception {
        broker = BrokerSupport.startEmbedded();
    }

    @AfterAll
    static void stop() {
        broker.stop();
    }

    static String id(String prefix) {
        return prefix + "-" + Long.toString(System.nanoTime(), 36);
    }

    @Test
    void defaultsKeepThePersistentSessionAndOtherSettersPreserveTheChoice() {
        PahoMessageBus.Config base = PahoMessageBus.Config.of("tcp://x:1", "c");
        assertFalse(base.cleanSession(), "운영 기본값은 cleanSession=false");
        assertFalse(new PahoMessageBus.Config("tcp://x:1", "c", null, null, null, 10, 10).cleanSession(),
                "예전 7개 인자 생성자도 false");
        PahoMessageBus.Config clean = base.withCleanSession(true);
        assertTrue(clean.cleanSession());
        assertTrue(clean.withLwt("t").cleanSession(), "withLwt 가 값을 잃지 않는다");
        assertTrue(clean.withCredentials("u", "p").cleanSession(), "withCredentials 가 값을 잃지 않는다");
        assertFalse(base.withLwt("t").cleanSession());
    }

    @Test
    void persistentSessionKeepsMessagesPublishedWhileOffline() throws Exception {
        String clientId = id("persist");
        List<String> got = new CopyOnWriteArrayList<>();
        PahoMessageBus first = new PahoMessageBus(PahoMessageBus.Config.of(broker.url(), clientId));
        first.subscribe("t/persist", (t, p) -> got.add(p));
        first.connect();
        first.close(); // 세션은 브로커에 남는다

        PahoMessageBus pub = new PahoMessageBus(PahoMessageBus.Config.of(broker.url(), id("pub")));
        pub.connect();
        pub.publish("t/persist", "while-offline");
        Thread.sleep(300);
        pub.close();

        PahoMessageBus again = new PahoMessageBus(PahoMessageBus.Config.of(broker.url(), clientId));
        again.subscribe("t/persist", (t, p) -> got.add(p));
        try {
            again.connect();
            assertTrue(await(() -> got.contains("while-offline"), 3000),
                    "같은 clientId 로 다시 붙으면 오프라인 중 메시지를 받는다: " + got);
        } finally {
            again.close();
        }
    }

    @Test
    void cleanSessionLeavesNothingBehindOnTheBroker() throws Exception {
        String clientId = id("clean");
        List<String> got = new CopyOnWriteArrayList<>();
        PahoMessageBus first = new PahoMessageBus(PahoMessageBus.Config.of(broker.url(), clientId)
                .withCleanSession(true));
        first.subscribe("t/clean", (t, p) -> got.add(p));
        first.connect();
        first.close(); // 세션이 지워진다

        PahoMessageBus pub = new PahoMessageBus(PahoMessageBus.Config.of(broker.url(), id("pub")));
        pub.connect();
        pub.publish("t/clean", "while-offline");
        Thread.sleep(300);
        pub.close();

        PahoMessageBus again = new PahoMessageBus(PahoMessageBus.Config.of(broker.url(), clientId)
                .withCleanSession(true));
        // 같은 토픽의 핸들러를 먼저 등록해 둔다. 브로커에 세션이 남아 있었다면 연결 직후 쌓인 메시지가 여기로 온다.
        again.subscribe("t/clean", (t, p) -> got.add(p));
        try {
            again.connect();
            Thread.sleep(1000);
            assertTrue(got.isEmpty(), "1회용 세션은 오프라인 중 메시지를 쌓지 않는다: " + got);
        } finally {
            again.close();
        }
    }
}
