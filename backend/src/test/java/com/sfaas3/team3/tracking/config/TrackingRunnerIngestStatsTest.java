package com.sfaas3.team3.tracking.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.sfaas3.team3.tracking.domain.AgvStatus;
import com.sfaas3.team3.tracking.domain.EquipmentEvent;
import com.sfaas3.team3.tracking.domain.EquipmentState;
import com.sfaas3.team3.tracking.domain.LineState;
import com.sfaas3.team3.tracking.domain.Vehicle;
import com.sfaas3.team3.tracking.domain.WorkOrderEvent;
import com.sfaas3.team3.tracking.dto.RejectReason;
import com.sfaas3.team3.tracking.mqtt.MessageSubscriber;
import com.sfaas3.team3.tracking.repository.TrackingRepository;
import com.sfaas3.team3.tracking.repository.TrackingSnapshot;
import com.sfaas3.team3.tracking.service.BrokerDropWatcher;
import com.sfaas3.team3.tracking.service.IngestStats;
import com.sfaas3.team3.tracking.service.TrackingService;
import com.sfaas3.team3.tracking.support.Messages;
import com.sfaas3.team3.tracking.support.Messages.Msg;
import com.sfaas3.team3.tracking.support.MutableClock;
import com.sfaas3.team3.tracking.support.TestMasterData;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.function.BiConsumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;

/**
 * #5 PR4-a: Runner 가 받은 메시지마다 처리 결과를 센다. 가짜 구독자가 handler 를 잡아 두고 메시지를 직접 넣는다.
 * 처리는 같은 스레드에서 끝나므로 검산은 항상 "처리 중인 메시지가 없을 때" 조건을 만족한다.
 */
class TrackingRunnerIngestStatsTest {

    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-07T01:00:00Z"));
    private final Messages msg = new Messages(clock);
    private final FailingRepository repository = new FailingRepository();
    private final TrackingService service =
            new TrackingService(TestMasterData.basic(), clock, repository, List.of());
    private final IngestStats stats = new IngestStats(service::rejectedCount, service.stateLatency());
    private BiConsumer<String, String> handler;
    private TrackingRunner runner;

    private final Logger runnerLog = (Logger) LoggerFactory.getLogger(TrackingRunner.class);
    private final Logger serviceLog = (Logger) LoggerFactory.getLogger(TrackingService.class);
    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();

    /** 저장소: 정상은 아무것도 안 하고, failure 를 넣으면 설비 상태 저장에서 그 예외를 던진다 */
    static final class FailingRepository implements TrackingRepository {
        volatile RuntimeException failure;

        @Override
        public void saveVehicle(Vehicle vehicle, WorkOrderEvent event) {
        }

        @Override
        public void saveEquipment(EquipmentState state, EquipmentEvent event) {
            if (failure != null) {
                throw failure;
            }
        }

        @Override
        public void saveLine(LineState state) {
        }

        @Override
        public void saveAgv(AgvStatus status) {
        }

        @Override
        public TrackingSnapshot loadAll() {
            return TrackingSnapshot.empty();
        }
    }

    private final MessageSubscriber subscriber = new MessageSubscriber() {
        @Override
        public void subscribe(List<String> topicFilters, BiConsumer<String, String> h) {
            handler = h;
        }

        @Override
        public void close() {
        }
    };

    @BeforeEach
    void setUp() {
        logs.start();
        runnerLog.addAppender(logs);
        serviceLog.addAppender(logs);
        runner = new TrackingRunner(service, subscriber, null, Duration.ofSeconds(2), 30, stats, Duration.ZERO);
        runner.start();
    }

    @AfterEach
    void tearDown() {
        runner.stop();
        runnerLog.detachAppender(logs);
        serviceLog.detachAppender(logs);
    }

    private void send(Msg m) {
        handler.accept(m.topic(), m.json());
    }

    private long count(String key) {
        return stats.snapshot().get(key);
    }

    private List<String> lines(Level level) {
        return logs.list.stream().filter(e -> e.getLevel() == level).map(ILoggingEvent::getFormattedMessage).toList();
    }

    @Test
    void acceptedStateAndEventAreCountedAsOk() {
        send(msg.equipStatus("Q-CV1", "RUN"));
        send(msg.equipEvent("S2-EQ1", "judgment"));

        assertThat(count("recv_state")).isEqualTo(1);
        assertThat(count("ok_state")).isEqualTo(1);
        assertThat(count("recv_event")).isEqualTo(1);
        assertThat(count("ok_event")).isEqualTo(1);
    }

    /** #7 PR4-c: 브로커 감시 연결은 처리 연결과 따로다. 감시 시작이 실패해도 메시지 처리는 그대로다 */
    @Test
    void brokerWatchFailureDoesNotAffectMessageProcessing() {
        BrokerDropWatcher watcher = new BrokerDropWatcher(new MessageSubscriber() {
            @Override
            public void subscribe(List<String> topicFilters, BiConsumer<String, String> h) {
                throw new IllegalStateException("MQTT 클라이언트를 만들 수 없다: bad-url"); // 연결 실패 흉내
            }

            @Override
            public void close() {
            }
        });
        watcher.start(); // 실패해도 예외가 나오지 않는다
        IngestStats watched = new IngestStats(service::rejectedCount, service.stateLatency(), watcher);
        @SuppressWarnings("unchecked")
        BiConsumer<String, String>[] processing = new BiConsumer[1];
        TrackingRunner other = new TrackingRunner(service, new MessageSubscriber() {
            @Override
            public void subscribe(List<String> topicFilters, BiConsumer<String, String> h) {
                processing[0] = h;
            }

            @Override
            public void close() {
            }
        }, null, Duration.ofSeconds(2), 30, watched, Duration.ZERO);
        other.start();
        try {
            Msg status = msg.equipStatus("Q-CV1", "RUN");
            processing[0].accept(status.topic(), status.json());

            assertThat(watched.snapshot().get("ok_state")).isEqualTo(1);
            assertThat(watched.summaryLine(Duration.ofSeconds(10))).endsWith(" broker_dropped=- broker_dropped_inc=0");
        } finally {
            other.stop();
        }
    }

    @Test
    void sameEventTwiceIsOneOkAndOneDup() {
        Msg event = msg.equipEvent("S2-EQ1", "judgment");
        send(event);
        send(event);

        assertThat(count("recv_event")).isEqualTo(2);
        assertThat(count("ok_event")).isEqualTo(1);
        assertThat(count("dup_event")).isEqualTo(1);
    }

    @Test
    void emptyPayloadIsRejectedAsMalformedWithUnknownKey() {
        handler.accept("ontrack/v1/equip/Q-CV1/status", "");

        assertThat(count("rej_state")).isEqualTo(1);
        assertThat(count("rej_MALFORMED")).isEqualTo(1);
        assertThat(lines(Level.WARN)).anySatisfy(line -> assertThat(line)
                .startsWith("메시지 거부 topic=ontrack/v1/equip/Q-CV1/status ")
                .endsWith(" msg_key=unknown"));
    }

    @Test
    void futureTsIsRejectedWithItsMsgKey() {
        Msg future = msg.equipStatus("Q-CV1", "RUN").with("ts", Messages.kst(clock.instant(), Duration.ofSeconds(6)));
        send(future);

        assertThat(count("rej_state")).isEqualTo(1);
        assertThat(count("rej_FUTURE_TS")).isEqualTo(1);
        assertThat(lines(Level.WARN)).anySatisfy(line ->
                assertThat(line).endsWith(" msg_key=" + future.body().get("msg_id").asString()));
    }

    @Test
    void unknownIdIsRejected() {
        send(msg.equipStatus("NO-SUCH-EQ", "RUN"));

        assertThat(count("rej_state")).isEqualTo(1);
        assertThat(count("rej_UNKNOWN_ID")).isEqualTo(1);
    }

    @Test
    void saveFailureIsCountedAndErrorLineHasMsgKey() {
        repository.failure = new DataIntegrityViolationException("value too long");
        Msg status = msg.equipStatus("Q-CV1", "RUN");
        send(status);

        assertThat(count("recv_state")).isEqualTo(1);
        assertThat(count("ok_state")).isZero();
        assertThat(count("fail_state")).isEqualTo(1);
        assertThat(count("fail_nontransient")).isEqualTo(1);
        assertThat(lines(Level.ERROR)).containsExactly(
                "메시지 저장 실패 topic=" + status.topic() + " msg_key=" + status.body().get("msg_id").asString());
    }

    @Test
    void receivedEqualsSumOfResultsAfterProcessing() {
        send(msg.equipStatus("Q-CV1", "RUN"));                                        // ok_state
        Msg event = msg.equipEvent("S2-EQ1", "judgment");
        send(event);                                                                   // ok_event
        send(event);                                                                   // dup_event
        handler.accept("ontrack/v1/equip/Q-CV1/status", "");                         // rej_state MALFORMED
        send(msg.equipEvent("NO-SUCH-EQ", "judgment"));                                // rej_event UNKNOWN_ID
        repository.failure = new DataIntegrityViolationException("value too long");
        send(msg.equipStatus("Q-CV1", "STOP"));                                       // fail_state

        IngestStats.Snapshot s = stats.snapshot();
        for (String kind : List.of("state", "event")) {
            long results = s.get("ok_" + kind) + s.get("dup_" + kind) + s.get("stale_" + kind)
                    + s.get("rej_" + kind) + s.get("fail_" + kind);
            assertThat(s.get("recv_" + kind)).as(kind).isEqualTo(results);
        }
        long byReason = 0;
        for (RejectReason r : RejectReason.values()) {
            byReason += s.get("rej_" + r.name());
        }
        assertThat(s.get("rej_state") + s.get("rej_event")).isEqualTo(byReason).isEqualTo(2);
        assertThat(s.get("recv_state") + s.get("recv_event")).isEqualTo(6);
    }

    /** #6 PR4-b: 반영된 상태 메시지의 지연이 요약 줄에 나온다. 설비 data 는 ok_state 에만 들어가고 lat_n 에는 없다 */
    @Test
    void acceptedStatusLatencyAppearsInSummaryLine() {
        Msg status = msg.equipStatus("Q-CV1", "RUN");
        Msg data = msg.equipData("Q-CV1");
        clock.advance(Duration.ofMillis(300)); // 실제로 기다리지 않고 수신 시각만 늦춘다
        send(status);
        send(data);

        assertThat(count("ok_state")).isEqualTo(2);
        assertThat(stats.summaryLine(Duration.ofSeconds(10)))
                .contains(" lat_n=1 lat_neg=0 lat_max_s=0.3 lat_p50_s=0.3 ");
    }

    @Test
    void zeroIntervalTurnsSummaryLogOff() {
        assertThat(runner.statsLogScheduled()).isFalse();
    }

    @Test
    void positiveIntervalSchedulesSummaryLog() {
        TrackingRunner on = new TrackingRunner(service, subscriber, null, Duration.ofSeconds(2), 30, stats,
                Duration.ofSeconds(10));
        on.start();
        try {
            assertThat(on.statsLogScheduled()).isTrue();
        } finally {
            on.stop();
        }
    }

    @Test
    void negativeIntervalFailsAtStartup() {
        assertThatThrownBy(() -> new TrackingRunner(service, subscriber, null, Duration.ofSeconds(2), 30, stats,
                Duration.ofSeconds(-1)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("stats-log-interval");
    }
}
