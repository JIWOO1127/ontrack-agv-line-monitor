package com.sfaas3.team3.tracking.mqtt;

import static org.assertj.core.api.Assertions.assertThat;

import com.sfaas3.team3.tracking.support.RequiresDocker;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.eclipse.paho.client.mqttv3.MqttClient;
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * #29 (계획 PR2 2-d 확인 필요): PahoMessageSubscriber.close() 가 처리 중인 콜백을 기다리는가. 진짜 Mosquitto 로 본다.
 *
 * <p>결과(Paho 1.2.5, 2026-12-10 관찰): <b>끝까지 기다리지 않는다.</b> close 는 Paho 안에서 기다리던 메시지를 콜백 스레드가
 * 모두 "꺼낼" 때까지만 기다린다. 마지막으로 꺼낸 메시지의 콜백은 close 가 돌아온 뒤에도 돈다(인터럽트되지 않는다).
 * 그래서 종료 순서(D38)의 "구독 닫기" 뒤에도 메시지 1건이 처리 중일 수 있다. 이 테스트는 그 동작을 적어 둔 것이다.
 * Paho 를 올려 이 테스트가 깨지면 동작이 바뀐 것이니 TrackingRunner.stopBatch 의 설명을 함께 고친다.
 */
@Testcontainers
@RequiresDocker
class PahoCloseMosquittoTest {

    private static final String TOPIC = "ontrack/v1/vehicle/event";
    private static final long HANDLE_MS = 600; // 콜백 하나가 걸리는 시간. 판정 여유가 되게 넉넉히 둔다

    @Container
    static final GenericContainer<?> MQTT = new GenericContainer<>("eclipse-mosquitto:2.0.22")
            .withExposedPorts(1883)
            .withCopyToContainer(Transferable.of("""
                    listener 1883
                    allow_anonymous true
                    log_dest stdout
                    """), "/mosquitto/config/mosquitto.conf")
            .waitingFor(Wait.forLogMessage(".*running.*", 1));

    @Test
    void close_는_처리_중인_콜백_하나가_끝나기를_기다리지_않는다() throws Exception {
        Observed seen = closeWhileHandling("ontrack-close-1", List.of("1"));

        assertThat(seen.finishedAtClose).as("close 가 돌아왔을 때 콜백은 아직 돌고 있다").isEmpty();
        assertThat(seen.closeMs).isLessThan(HANDLE_MS / 2);
        assertThat(seen.finishedLater).as("그 콜백은 close 뒤에 끝까지 돈다").containsExactly("1");
    }

    @Test
    void close_는_기다리던_메시지를_모두_꺼낼_때까지만_기다리고_마지막_콜백은_close_뒤에_끝난다() throws Exception {
        Observed seen = closeWhileHandling("ontrack-close-3", List.of("1", "2", "3")); // 1 처리 중, 2·3 은 Paho 안에서 대기

        assertThat(seen.finishedAtClose).containsExactly("1", "2"); // 3 을 꺼낸 순간 close 가 돌아온다
        assertThat(seen.finishedLater).containsExactly("1", "2", "3");
    }

    /** 첫 메시지의 콜백이 도는 동안 close 를 부른다 */
    private static Observed closeWhileHandling(String clientId, List<String> payloads) throws Exception {
        String url = "tcp://" + MQTT.getHost() + ":" + MQTT.getMappedPort(1883);
        List<String> finished = new CopyOnWriteArrayList<>();
        CountDownLatch subscribed = new CountDownLatch(1);
        CountDownLatch entered = new CountDownLatch(1);
        PahoMessageSubscriber subscriber = new PahoMessageSubscriber(new MqttSettings(url, clientId, 1));
        subscriber.subscribe(List.of(TOPIC), (topic, payload) -> {
            entered.countDown();
            sleep(HANDLE_MS); // 처리가 오래 걸리는 메시지
            finished.add(payload);
        }, reconnect -> subscribed.countDown());
        assertThat(subscribed.await(10, TimeUnit.SECONDS)).isTrue();

        MqttClient publisher = new MqttClient(url, clientId + "-pub", new MemoryPersistence());
        publisher.connect();
        for (String payload : payloads) {
            publisher.publish(TOPIC, payload.getBytes(StandardCharsets.UTF_8), 1, false);
        }
        publisher.disconnect();
        publisher.close();
        assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
        sleep(HANDLE_MS / 3); // 나머지 메시지가 구독자에 도착할 시간

        long started = System.nanoTime();
        subscriber.close();
        long closeMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
        List<String> finishedAtClose = List.copyOf(finished);
        sleep(2 * HANDLE_MS); // 닫은 뒤에 더 처리되는 것이 있는지 본다
        return new Observed(closeMs, finishedAtClose, List.copyOf(finished));
    }

    private record Observed(long closeMs, List<String> finishedAtClose, List<String> finishedLater) {
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
