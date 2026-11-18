package com.sfaas3.team3.fms.mqtt.adapter;

import static com.sfaas3.team3.fms.mqtt.BrokerSupport.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sfaas3.team3.fms.mqtt.BrokerSupport;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * 계획 하나가 task 를 한꺼번에(10건 넘게) 발행해도 'MQTT publish error' 로 거절되지 않는다.
 * Paho 기본 max inflight 는 10이라 예전에는 11번째부터 거절되고 다시 보내지 않았다.
 * 브로커는 항상 새 임베디드 Moquette 다(공유 브로커에 시험 메시지를 남기지 않는다).
 */
class PahoInflightTest {
    static BrokerSupport broker;

    @BeforeAll
    static void start() throws Exception {
        // 기본은 임베디드 Moquette. 실제 Mosquitto 로 볼 때만: FMS_INFLIGHT_E2E=1 FMS_MQTT_URL=tcp://127.0.0.1:<임시 브로커 포트>
        // (공유 브로커에는 붙이지 말고, 이 시험 전용으로 따로 띄운 브로커를 쓴다)
        broker = System.getenv("FMS_INFLIGHT_E2E") != null ? BrokerSupport.start() : BrokerSupport.startEmbedded();
    }

    @AfterAll
    static void stop() {
        broker.stop();
    }

    static String id(String prefix) {
        return prefix + "-" + Long.toString(System.nanoTime(), 36);
    }

    private static List<String> expected(int n) {
        List<String> l = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            l.add("m" + i);
        }
        return l;
    }

    @Test
    void moreThanTenPublishesInARowAreAllSentWithoutFailure() throws Exception {
        int n = 40; // 계획 06 의 17건보다 많게
        List<String> got = new CopyOnWriteArrayList<>();
        try (PahoMessageBus sub = new PahoMessageBus(
                     PahoMessageBus.Config.of(broker.url(), id("sub")).withCleanSession(true));
                PahoMessageBus pub = new PahoMessageBus(
                        PahoMessageBus.Config.of(broker.url(), id("pub")).withCleanSession(true))) {
            sub.subscribe("t/inflight/default", (t, p) -> got.add(p));
            sub.connect();
            pub.connect();
            for (String m : expected(n)) {
                pub.publish("t/inflight/default", m);
            }
            assertTrue(await(() -> got.size() >= n, 5000), "받은 수 " + got.size() + "/" + n);
            assertEquals(expected(n), got, "순서도 유지된다");
            assertEquals(0, pub.publishFailures(), "publish error 0건");
            assertEquals(0, pub.pendingPublishes());
        }
    }

    @Test
    void publishesRejectedByTheInflightLimitAreRetriedInOrder() throws Exception {
        int n = 300;
        List<String> got = new CopyOnWriteArrayList<>();
        try (PahoMessageBus sub = new PahoMessageBus(
                     PahoMessageBus.Config.of(broker.url(), id("sub")).withCleanSession(true));
                PahoMessageBus pub = new PahoMessageBus(
                        PahoMessageBus.Config.of(broker.url(), id("pub")).withCleanSession(true)).maxInflight(1)) {
            sub.subscribe("t/inflight/tight", (t, p) -> got.add(p));
            sub.connect();
            pub.connect();
            for (String m : expected(n)) {
                pub.publish("t/inflight/tight", m);
            }
            assertTrue(await(() -> got.size() >= n, 10000), "받은 수 " + got.size() + "/" + n);
            assertEquals(expected(n), got, "다시 보내도 순서가 바뀌지 않는다");
            assertEquals(0, pub.publishFailures(), "한도에 막힌 것은 실패가 아니다");
            assertTrue(pub.publishRetries() > 0, "한도 1로는 다시 시도가 실제로 일어나야 시험이 의미 있다");
            assertEquals(0, pub.pendingPublishes());
        }
    }

    @Test
    void whenTheBacklogOverflowsTheOldestAreDroppedAndTheNewestKept() throws Exception {
        int n = 3000;
        List<String> got = new CopyOnWriteArrayList<>();
        try (PahoMessageBus sub = new PahoMessageBus(
                     PahoMessageBus.Config.of(broker.url(), id("sub")).withCleanSession(true));
                PahoMessageBus pub = new PahoMessageBus(
                        PahoMessageBus.Config.of(broker.url(), id("pub")).withCleanSession(true))
                        .maxInflight(1).maxBacklog(20)) {
            sub.subscribe("t/inflight/overflow", (t, p) -> got.add(p));
            sub.connect();
            pub.connect();
            List<String> all = expected(n);
            for (String m : all) {
                pub.publish("t/inflight/overflow", m);
            }
            String last = all.get(n - 1);
            assertTrue(await(() -> got.contains(last), 10000), "가장 최근 메시지는 남아서 전달된다");
            assertTrue(await(() -> pub.pendingPublishes() == 0, 5000));
            assertTrue(pub.droppedPublishes() > 0, "상한 20으로 3000건을 몰아 보내면 버려진 것이 있어야 한다");
            assertEquals(n, got.size() + pub.droppedPublishes(), "받은 수 + 버린 수 = 보낸 수");
            assertTrue(pub.pendingPublishes() <= 20);
            List<Integer> idx = new ArrayList<>();
            for (String m : got) {
                idx.add(Integer.parseInt(m.substring(1)));
            }
            for (int i = 1; i < idx.size(); i++) {
                assertTrue(idx.get(i) > idx.get(i - 1), "남은 것의 순서는 유지된다");
            }
            assertEquals(0, pub.publishFailures(), "버린 것은 발행 실패와 따로 센다");
        }
    }

    /**
     * 현재 동작을 고정하는 시험(특성 시험): 브로커가 내려간 동안의 발행은 대기열에 쌓이지 않고 실패로 센다.
     * 연결 끊김도 쌓아 두도록 바꾸면 이 시험을 함께 바꾼다.
     */
    @Test
    void publishesWhileTheBrokerIsDownAreCountedAsFailuresNotQueued() throws Exception {
        BrokerSupport own = BrokerSupport.startEmbedded(); // 공용 broker 를 내리지 않으려고 이 시험 전용
        try (PahoMessageBus pub = new PahoMessageBus(
                PahoMessageBus.Config.of(own.url(), id("pub")).withCleanSession(true))) {
            pub.connect();
            own.stop();
            assertTrue(await(() -> !pub.isConnected(), 10000), "끊김을 알아챈다");
            for (int i = 0; i < 5; i++) {
                pub.publish("t/inflight/down", "m" + i);
            }
            assertTrue(await(() -> pub.publishFailures() >= 5, 5000), "실패 수 " + pub.publishFailures());
            assertEquals(0, pub.pendingPublishes(), "끊김은 대기열에 쌓지 않는다(한도 거절과 다르다)");
        } finally {
            own.stop();
        }
    }

    /**
     * 실제 브로커를 재시작해 자동 재연결을 본다. 임시 컨테이너 이름을 FMS_INFLIGHT_RESTART_CONTAINER 로 준다
     * (공용 compose 브로커 이름을 주지 않는다). 없으면 건너뛴다.
     */
    @Test
    @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named = "FMS_INFLIGHT_RESTART_CONTAINER", matches = ".+")
    void afterTheBrokerRestartsThePublisherReconnectsAndSendsAgain() throws Exception {
        String container = System.getenv("FMS_INFLIGHT_RESTART_CONTAINER");
        List<String> got = new CopyOnWriteArrayList<>();
        try (PahoMessageBus sub = new PahoMessageBus(
                     PahoMessageBus.Config.of(broker.url(), id("sub")).withCleanSession(true));
                PahoMessageBus pub = new PahoMessageBus(
                        PahoMessageBus.Config.of(broker.url(), id("pub")).withCleanSession(true))) {
            sub.subscribe("t/inflight/restart", (t, p) -> got.add(p));
            sub.connect();
            pub.connect();
            pub.publish("t/inflight/restart", "before");
            assertTrue(await(() -> got.contains("before"), 5000));
            Process pr = new ProcessBuilder("docker", "restart", container).redirectErrorStream(true).start();
            assertEquals(0, pr.waitFor(), "docker restart 실패");
            assertTrue(await(() -> pub.isConnected() && sub.isConnected(), 30000), "자동 재연결");
            pub.publish("t/inflight/restart", "after");
            assertTrue(await(() -> got.contains("after"), 10000), "재연결 뒤 발행이 전달된다. 받은 것: " + got);
        }
    }

    @Test
    void maxInflightMustBePositive() throws Exception {
        try (PahoMessageBus pub = new PahoMessageBus(
                PahoMessageBus.Config.of(broker.url(), id("pub")).withCleanSession(true))) {
            org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, () -> pub.maxInflight(0));
            org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, () -> pub.maxInflight(-1));
        }
    }

    @Test
    void maxBacklogMustBePositive() throws Exception {
        try (PahoMessageBus pub = new PahoMessageBus(
                PahoMessageBus.Config.of(broker.url(), id("pub")).withCleanSession(true))) {
            org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, () -> pub.maxBacklog(0));
        }
    }
}
