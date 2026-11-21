package com.sfaas3.team3.tracking.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.sfaas3.team3.plan.mqtt.MessagePublisher;
import com.sfaas3.team3.plan.mqtt.PublishException;
import com.sfaas3.team3.tracking.domain.AgvStatus;
import com.sfaas3.team3.tracking.domain.EquipmentEvent;
import com.sfaas3.team3.tracking.domain.EquipmentState;
import com.sfaas3.team3.tracking.domain.LineState;
import com.sfaas3.team3.tracking.domain.Vehicle;
import com.sfaas3.team3.tracking.domain.WorkOrderEvent;
import com.sfaas3.team3.tracking.mqtt.MessageSubscriber;
import com.sfaas3.team3.tracking.repository.TrackingRepository;
import com.sfaas3.team3.tracking.repository.TrackingSnapshot;
import com.sfaas3.team3.tracking.service.ResyncRequestService;
import com.sfaas3.team3.tracking.service.TrackingService;
import com.sfaas3.team3.tracking.support.TestMasterData;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** T3-73: 복구 → 구독 → resync-request 순서. 발행 클라이언트가 늦게 붙으면 정해진 횟수까지 다시 시도한다. */
class TrackingRunnerResyncTest {
    final List<String> events = new CopyOnWriteArrayList<>();
    TrackingRunner runner;

    /** 처음 failures 번은 실패하고, 시도 수를 센다. */
    final class Publisher implements MessagePublisher {
        final AtomicInteger attempts = new AtomicInteger();
        volatile int failures;

        @Override
        public void publish(String topic, byte[] payload, int qos, boolean retained) {
            attempts.incrementAndGet();
            if (failures > 0) {
                failures--;
                throw new PublishException(PublishException.Kind.NOT_SENT, "not connected yet");
            }
            events.add("publish " + topic);
        }
    }

    final MessageSubscriber subscriber = new MessageSubscriber() {
        @Override
        public void subscribe(List<String> topicFilters, BiConsumer<String, String> handler) {
            events.add("subscribe");
        }

        @Override
        public void close() {
        }
    };

    TrackingRunner runner(Publisher pub, int maxAttempts) {
        Clock clock = Clock.systemUTC();
        TrackingService service = new TrackingService(TestMasterData.basic(), clock, TrackingRepository.NONE,
                List.of());
        runner = new TrackingRunner(service, subscriber,
                new ResyncRequestService(TrackingRepository.NONE, pub, clock), Duration.ofMillis(20), maxAttempts);
        return runner;
    }

    @AfterEach
    void stop() {
        if (runner != null) {
            runner.stop();
        }
    }

    static void await(java.util.function.BooleanSupplier ok) throws InterruptedException {
        for (int i = 0; i < 100 && !ok.getAsBoolean(); i++) {
            Thread.sleep(20);
        }
    }

    @Test
    void sendsOneResyncRequestAfterSubscribing() throws Exception {
        Publisher pub = new Publisher();
        runner(pub, 30).start();
        await(() -> events.size() >= 2);
        Thread.sleep(100); // 더 나가지 않는지 본다
        assertThat(events).containsExactly("subscribe", "publish ontrack/v1/ontrack/resync-request");
    }

    @Test
    void retriesUntilThePublisherAcceptsThenStops() throws Exception {
        Publisher pub = new Publisher();
        pub.failures = 2;
        runner(pub, 30).start();
        await(() -> events.contains("publish ontrack/v1/ontrack/resync-request"));
        Thread.sleep(100);
        assertThat(pub.attempts.get()).isEqualTo(3);
        assertThat(events).filteredOn(e -> e.startsWith("publish")).hasSize(1);
    }

    // ---- 구독이 늦게 끝나는 경우 (11/20 측정에서 찾은 결함) ----

    /** 보낸 resync-request 본문을 모으는 발행 가짜. */
    static final class RecordingPublisher implements MessagePublisher {
        final List<JsonNode> sent = new CopyOnWriteArrayList<>();

        @Override
        public void publish(String topic, byte[] payload, int qos, boolean retained) {
            sent.add(JSON.readTree(new String(payload, StandardCharsets.UTF_8)));
        }
    }

    /** 실제 MQTT 처럼 구독이 뒤에서 끝나는 가짜. 시험이 subscribed()·connectionLost() 를 직접 부른다. */
    static final class LateSubscriber implements MessageSubscriber {
        volatile SubscriptionListener listener;
        volatile Runnable onSubscribeCall = () -> { };

        @Override
        public void subscribe(List<String> topicFilters, BiConsumer<String, String> handler) {
            onSubscribeCall.run(); // 알림 없는 구독: 언제 끝났는지 알 수 없다
        }

        @Override
        public void subscribe(List<String> topicFilters, BiConsumer<String, String> handler,
                              SubscriptionListener listener) {
            this.listener = listener;
            onSubscribeCall.run(); // 여기서는 아직 구독이 끝나지 않았다
        }

        SubscriptionListener listener() {
            assertThat(listener).as("TrackingRunner 는 구독 완료 알림을 받는 subscribe 를 써야 한다").isNotNull();
            return listener;
        }

        @Override
        public void close() {
        }
    }

    /** lastTaskTs 만 바꿀 수 있는 저장소 가짜. */
    static final class MovingLastTs implements TrackingRepository {
        volatile Instant lastTs;

        @Override
        public Optional<Instant> lastTaskTs() {
            return Optional.ofNullable(lastTs);
        }

        @Override
        public void saveVehicle(Vehicle vehicle, WorkOrderEvent event) {
        }

        @Override
        public void saveEquipment(EquipmentState state, EquipmentEvent event) {
        }

        @Override
        public void saveLine(LineState state) {
        }

        @Override
        public void saveAgv(AgvStatus status) {
        }

        @Override
        public TrackingSnapshot loadAll() {
            return TrackingRepository.NONE.loadAll();
        }
    }

    static final JsonMapper JSON = JsonMapper.builder().build();
    static final Instant T1 = Instant.parse("2026-11-20T09:37:40.473Z");
    static final Instant T2 = Instant.parse("2026-11-20T09:47:47.600Z");

    TrackingRunner lateRunner(LateSubscriber sub, MovingLastTs repo, RecordingPublisher pub) {
        Clock clock = Clock.systemUTC();
        TrackingService service = new TrackingService(TestMasterData.basic(), clock, TrackingRepository.NONE,
                List.of());
        runner = new TrackingRunner(service, sub, new ResyncRequestService(repo, pub, clock), Duration.ofMillis(20),
                30);
        return runner;
    }

    static Instant since(JsonNode n) {
        return OffsetDateTime.parse(n.get("since").asString()).toInstant();
    }

    @Test
    void waitsForTheSubscriptionBeforeSendingResync() throws Exception {
        LateSubscriber sub = new LateSubscriber();
        RecordingPublisher pub = new RecordingPublisher();
        lateRunner(sub, new MovingLastTs(), pub).start();

        Thread.sleep(200); // 구독이 아직 안 끝났다(측정: 구독 완료는 resync-request 0.39초 뒤)
        assertThat(pub.sent).as("구독이 끝나기 전에는 보내지 않는다").isEmpty();

        sub.listener().subscribed(false);
        await(() -> !pub.sent.isEmpty());
        Thread.sleep(100);
        assertThat(pub.sent).hasSize(1);
    }

    @Test
    void sendsAgainWithANewMsgIdAfterReconnect() throws Exception {
        LateSubscriber sub = new LateSubscriber();
        RecordingPublisher pub = new RecordingPublisher();
        lateRunner(sub, new MovingLastTs(), pub).start();
        sub.listener().subscribed(false);
        await(() -> pub.sent.size() >= 1);

        sub.listener().connectionLost();
        sub.listener().subscribed(true);
        await(() -> pub.sent.size() >= 2);
        Thread.sleep(100);

        assertThat(pub.sent).hasSize(2);
        assertThat(pub.sent.get(1).get("msg_id").asString())
                .as("새 요청이라 FMS 가 같은 msg_id 로 보고 무시하면 안 된다")
                .isNotEqualTo(pub.sent.get(0).get("msg_id").asString());
    }

    @Test
    void sinceIsFixedBeforeSubscribing() throws Exception {
        LateSubscriber sub = new LateSubscriber();
        MovingLastTs repo = new MovingLastTs();
        repo.lastTs = T1;                             // 복구한 DB 의 마지막 fms_task.ts
        sub.onSubscribeCall = () -> repo.lastTs = T2; // 구독하자마자 실시간 메시지가 먼저 저장된다
        RecordingPublisher pub = new RecordingPublisher();
        lateRunner(sub, repo, pub).start();
        sub.listener().subscribed(false);
        await(() -> !pub.sent.isEmpty());

        assertThat(since(pub.sent.get(0))).as("꺼져 있던 동안의 기록을 받으려면 구독 전 값이어야 한다").isEqualTo(T1);
    }

    @Test
    void sinceAfterReconnectIsTheValueWhenTheConnectionWasLost() throws Exception {
        LateSubscriber sub = new LateSubscriber();
        MovingLastTs repo = new MovingLastTs();
        RecordingPublisher pub = new RecordingPublisher();
        lateRunner(sub, repo, pub).start();
        sub.listener().subscribed(false);
        await(() -> !pub.sent.isEmpty());

        repo.lastTs = T1;
        sub.listener().connectionLost();
        repo.lastTs = T2; // 다시 붙자마자 실시간 메시지가 먼저 저장된다
        sub.listener().subscribed(true);
        await(() -> pub.sent.size() >= 2);

        assertThat(since(pub.sent.get(1))).isEqualTo(T1);
    }

    @Test
    void givesUpAfterTheMaximumAttempts() throws Exception {
        Publisher pub = new Publisher();
        pub.failures = 1_000;
        runner(pub, 3).start();
        await(() -> pub.attempts.get() >= 3);
        Thread.sleep(150);
        assertThat(pub.attempts.get()).isEqualTo(3);
    }
}
