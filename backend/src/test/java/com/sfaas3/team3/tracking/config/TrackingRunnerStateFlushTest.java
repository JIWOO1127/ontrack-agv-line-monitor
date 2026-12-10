package com.sfaas3.team3.tracking.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import com.sfaas3.team3.tracking.domain.AgvStatus;
import com.sfaas3.team3.tracking.domain.EquipState;
import com.sfaas3.team3.tracking.domain.EquipmentEvent;
import com.sfaas3.team3.tracking.domain.EquipmentState;
import com.sfaas3.team3.tracking.domain.LineState;
import com.sfaas3.team3.tracking.domain.Vehicle;
import com.sfaas3.team3.tracking.domain.WorkOrderEvent;
import com.sfaas3.team3.tracking.mqtt.MessageSubscriber;
import com.sfaas3.team3.tracking.repository.TrackingRepository;
import com.sfaas3.team3.tracking.repository.TrackingSnapshot;
import com.sfaas3.team3.tracking.service.BrokerDropWatcher;
import com.sfaas3.team3.tracking.service.HandleResult;
import com.sfaas3.team3.tracking.service.IngestStats;
import com.sfaas3.team3.tracking.service.StateChangeBuffer;
import com.sfaas3.team3.tracking.service.StateFlusher;
import com.sfaas3.team3.tracking.service.StateWriteMode;
import com.sfaas3.team3.tracking.service.TrackingService;
import com.sfaas3.team3.tracking.support.Messages;
import com.sfaas3.team3.tracking.support.Messages.Msg;
import com.sfaas3.team3.tracking.support.MutableClock;
import com.sfaas3.team3.tracking.support.TestMasterData;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;

/**
 * #29 (계획 PR2 2-d): Runner 가 저장 방식에 따라 입구를 고르고(D33), 종료 순서를 지킨다(D38). 요약 줄 새 키(D37).
 * DB·브로커 없이 가짜로 본다. 실제 DB·Spring 은 StateWriteModeSpringTest.
 */
class TrackingRunnerStateFlushTest {

    private static final String EQUIP = "S2-EQ1";
    private static final Duration LONG = Duration.ofHours(1); // 타이머는 만들되 테스트 동안 돌지 않게

    /** 요약 줄에서 broker_dropped_inc 뒤에 붙는 키. 이 순서가 형식 약속이다(docs/measure/ingest-stats-log.md 2.4) */
    private static final List<String> NEW_KEYS = List.of("state_write_mode", "flush_n", "flush_ok", "flush_fail",
            "flush_fail_transient", "flush_fail_nontransient", "flush_fail_other", "flush_fail_streak",
            "flush_rows_equip", "flush_rows_line", "flush_rows_agv", "flush_rows_event", "flush_rows_dropped",
            "flush_events_dropped", "flush_keys_separate", "flush_pending", "flush_pending_events", "flush_ms_sum",
            "flush_ms_max", "save_lat_n", "save_lat_max_s", "save_lat_b");

    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-10T01:00:00Z"));
    private final Messages msg = new Messages(clock);
    /** 일어난 순서: close(구독 닫기), judged(판정 1번 끝), save(묶음 저장), summary(요약 줄) */
    private final List<String> order = new CopyOnWriteArrayList<>();
    private final FakeRepository repository = new FakeRepository();
    private final FakeSubscriber subscriber = new FakeSubscriber();
    private final Logger runnerLog = (Logger) LoggerFactory.getLogger(TrackingRunner.class);
    private final AppenderBase<ILoggingEvent> summaryWatcher = new AppenderBase<>() {
        @Override
        protected void append(ILoggingEvent event) {
            if (event.getFormattedMessage().startsWith("ingest_stats ")) {
                order.add("summary");
            }
        }
    };
    private TrackingRunner runner;

    @AfterEach
    void tearDown() {
        if (runner != null && runner.isRunning()) {
            runner.stop();
        }
        runnerLog.detachAppender(summaryWatcher);
    }

    // ---------- 라우팅 (D33) ----------

    @Test
    void batch_에서_상태_토픽은_handleState_사건_토픽은_handle_로_간다() {
        RecordingService service = batchService();
        IngestStats stats = start(service, flusher(service), LONG, LONG);

        send(msg.equipStatus(EQUIP, "RUN"));
        send(msg.lineStatus("BF", "RUN", 1, 2));
        send(msg.agvState("AGV-B01", 1));
        send(msg.equipData(EQUIP));
        send(msg.equipEvent(EQUIP, "judgment"));

        assertThat(service.calls).containsExactly("handleState", "handleState", "handleState", "handleState", "handle");
        assertThat(stats.snapshot().get("ok_state")).isEqualTo(4);
        assertThat(stats.snapshot().get("ok_event")).isEqualTo(1);
        assertThat(repository.saved).as("batch 는 메시지를 받을 때 저장하지 않는다").isEmpty();
    }

    @Test
    void batch_에서_1초_판정은_markCommLost_를_부른다() {
        RecordingService service = batchService();
        start(service, flusher(service), LONG, LONG);

        await().atMost(Duration.ofSeconds(3)).until(() -> service.calls.contains("markCommLost"));

        assertThat(service.calls).doesNotContain("checkCommLost");
    }

    @Test
    void immediate_는_모든_토픽을_handle_로_보내고_판정은_checkCommLost_다() {
        RecordingService service = new RecordingService(StateWriteMode.IMMEDIATE);
        start(service, null, LONG, LONG);

        send(msg.equipStatus(EQUIP, "RUN"));
        send(msg.equipEvent(EQUIP, "judgment"));
        await().atMost(Duration.ofSeconds(3)).until(() -> service.calls.contains("checkCommLost"));

        assertThat(service.calls).contains("handle").doesNotContain("handleState", "markCommLost");
        assertThat(repository.saved).as("immediate 는 받을 때 바로 저장한다").containsExactly("equipment " + EQUIP);
    }

    // ---------- 저장 주기 ----------

    @Test
    void batch_는_저장_주기마다_묶음을_저장한다() {
        RecordingService service = batchService();
        start(service, flusher(service), LONG, Duration.ofMillis(50));

        send(msg.equipStatus(EQUIP, "RUN"));

        await().atMost(Duration.ofSeconds(3)).until(() -> repository.lastEquipment != null);
        assertThat(repository.lastEquipment.state()).isEqualTo(EquipState.RUN);
    }

    // ---------- 종료 순서 (D38) ----------

    @Test
    void batch_는_stop_하면_구독을_닫은_뒤_마지막_저장을_하고_요약_줄을_남긴다() {
        RecordingService service = batchService();
        start(service, flusher(service), LONG, LONG); // 주기 저장이 돌지 않으므로 DB 에 가는 길은 종료 저장뿐이다
        send(msg.equipStatus(EQUIP, "RUN"));
        send(msg.equipStatus(EQUIP, "STOP"));

        runner.stop();

        assertThat(order).containsExactly("close", "save", "summary");
        assertThat(repository.lastEquipment.state()).as("마지막 값").isEqualTo(EquipState.STOP);
        assertThat(service.pendingStateKeys()).isZero();
    }

    @Test
    void batch_는_돌고_있는_판정이_끝난_뒤에_마지막_저장을_한다() throws Exception {
        RecordingService service = batchService();
        service.holdJudge = new CountDownLatch(1);
        start(service, flusher(service), Duration.ZERO, LONG);
        send(msg.equipStatus(EQUIP, "RUN"));
        assertThat(service.judgeEntered.await(3, TimeUnit.SECONDS)).isTrue(); // 판정이 돌고 있다

        Thread stopping = new Thread(runner::stop);
        stopping.start();
        await().atMost(Duration.ofSeconds(3)).until(() -> order.contains("close"));
        Thread.sleep(300); // 판정이 끝나지 않았으니 stop 은 저장으로 넘어가지 못한다
        assertThat(order).containsExactly("close");

        service.holdJudge.countDown();
        stopping.join(5_000);

        assertThat(order).containsExactly("close", "judged", "save");
    }

    @Test
    void 요약_로그를_끄면_stop_에서도_요약_줄을_남기지_않는다() {
        RecordingService service = batchService();
        start(service, flusher(service), Duration.ZERO, LONG);
        send(msg.equipStatus(EQUIP, "RUN"));

        runner.stop();

        assertThat(order).containsExactly("close", "save");
    }

    @Test
    void immediate_의_stop_은_저장기도_마지막_요약_줄도_부르지_않는다() {
        RecordingService service = new RecordingService(StateWriteMode.IMMEDIATE);
        start(service, null, LONG, LONG);
        send(msg.equipStatus(EQUIP, "RUN"));
        repository.saved.clear();

        runner.stop();

        assertThat(order).containsExactly("close");
        assertThat(repository.saved).isEmpty();
    }

    // ---------- 설정이 틀리면 시작하지 않는다 ----------

    @Test
    void 모르는_저장_방식_값이면_시작하지_않는다() {
        TrackingConfig config = new TrackingConfig();

        assertThat(config.stateWriteMode("immediate")).isEqualTo(StateWriteMode.IMMEDIATE);
        assertThat(config.stateWriteMode("batch")).isEqualTo(StateWriteMode.BATCH);
        for (String bad : List.of("", "BATCH", "async")) {
            assertThatThrownBy(() -> config.stateWriteMode(bad)).as("값 '%s'", bad)
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("ontrack.tracking.state-write-mode")
                    .hasMessageContaining("immediate")
                    .hasMessageContaining("batch");
        }
    }

    @Test
    void 저장_주기가_0_이하면_시작하지_않는다() {
        RecordingService service = batchService();
        for (Duration bad : List.of(Duration.ZERO, Duration.ofSeconds(-1))) {
            assertThatThrownBy(() -> runnerOf(service, flusher(service), stats(service, null), LONG, bad))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("state-flush-interval");
        }
    }

    @Test
    void 서비스의_저장_방식과_저장기가_맞지_않으면_시작하지_않는다() {
        RecordingService batch = batchService();
        RecordingService immediate = new RecordingService(StateWriteMode.IMMEDIATE);

        // batch 서비스에 저장기가 없으면 바뀜 표시가 영영 DB 로 가지 않는다
        assertThatThrownBy(() -> runnerOf(batch, null, stats(batch, null), LONG, LONG))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("state-write-mode");
        assertThatThrownBy(() -> runnerOf(immediate, flusher(batch), stats(immediate, null), LONG, LONG))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("state-write-mode");
    }

    // ---------- 요약 줄 새 키 (D37) ----------

    @Test
    void batch_요약_줄은_기존_키_뒤에_새_키가_정해진_순서로_붙는다() {
        RecordingService service = batchService();
        StateFlusher flusher = flusher(service);
        IngestStats stats = start(service, flusher, LONG, LONG);
        send(msg.equipStatus(EQUIP, "RUN"));
        send(msg.lineStatus("BF", "RUN", 1, 2));
        send(msg.agvState("AGV-B01", 1));
        clock.advance(Duration.ofMillis(400)); // 표시 뒤 0.4초에 커밋
        flusher.flush();

        String line = stats.summaryLine(Duration.ofSeconds(10));

        String tail = line.substring(line.indexOf(" broker_dropped_inc=0 ") + " broker_dropped_inc=0 ".length());
        List<String> tokens = Arrays.asList(tail.split(" "));
        assertThat(tokens).allMatch(t -> t.matches("[a-z_]+=[^\\s=]+"), "key=value, 값이 비지 않고 공백이 없다");
        assertThat(tokens.stream().map(t -> t.substring(0, t.indexOf('=')))).containsExactlyElementsOf(NEW_KEYS);
        assertThat(NEW_KEYS).noneMatch(k -> k.startsWith("rej_") || k.startsWith("fail_")); // ingest_log.py 가 세는 이름
        assertThat(tail).startsWith("state_write_mode=batch flush_n=1 flush_ok=1 flush_fail=0 ")
                .contains(" flush_rows_equip=1 flush_rows_line=1 flush_rows_agv=1 ")
                .contains(" flush_pending=0 flush_pending_events=0 ")
                .contains(" save_lat_n=3 save_lat_max_s=0.4 save_lat_b=0,0,0,0,0,0,0,0,0,0,3,0,");
        assertThat(line).startsWith("ingest_stats period_s=10 recv_state=3 ok_state=3 ");
    }

    @Test
    void immediate_요약_줄도_새_키를_모두_적고_값은_0_이다() {
        RecordingService service = new RecordingService(StateWriteMode.IMMEDIATE);
        IngestStats stats = start(service, null, LONG, LONG);
        send(msg.equipStatus(EQUIP, "RUN"));

        String line = stats.summaryLine(Duration.ofSeconds(10));

        assertThat(line).endsWith(" broker_dropped=- broker_dropped_inc=0 state_write_mode=immediate flush_n=0 flush_ok=0"
                + " flush_fail=0 flush_fail_transient=0 flush_fail_nontransient=0 flush_fail_other=0 flush_fail_streak=0"
                + " flush_rows_equip=0 flush_rows_line=0 flush_rows_agv=0 flush_rows_event=0 flush_rows_dropped=0"
                + " flush_events_dropped=0 flush_keys_separate=0 flush_pending=0 flush_pending_events=0 flush_ms_sum=0"
                + " flush_ms_max=0 save_lat_n=0 save_lat_max_s=- save_lat_b=" + "0,".repeat(30) + "0");
    }

    @Test
    void 저장_방식을_주지_않은_IngestStats_는_기존_줄_그대로다() {
        RecordingService service = new RecordingService(StateWriteMode.IMMEDIATE);
        IngestStats old = new IngestStats(service::rejectedCount, service.stateLatency());

        assertThat(old.summaryLine(Duration.ofSeconds(10))).endsWith(" broker_dropped=- broker_dropped_inc=0");
    }

    // ---------- 도우미 ----------

    private RecordingService batchService() {
        return new RecordingService(StateWriteMode.BATCH);
    }

    private StateFlusher flusher(TrackingService service) {
        return new StateFlusher(service, repository, new NoTransactions(), clock, StateFlusher.DEFAULT_WARN_EVERY);
    }

    private IngestStats stats(TrackingService service, StateFlusher flusher) {
        return new IngestStats(service::rejectedCount, service.stateLatency(), BrokerDropWatcher.disabled(),
                service.stateWriteMode(), flusher == null ? null : flusher::stats);
    }

    private TrackingRunner runnerOf(TrackingService service, StateFlusher flusher, IngestStats stats,
                                    Duration statsInterval, Duration flushInterval) {
        return new TrackingRunner(service, subscriber, null, Duration.ofSeconds(2), 30, stats, statsInterval,
                flusher, flushInterval);
    }

    private IngestStats start(TrackingService service, StateFlusher flusher, Duration statsInterval,
                              Duration flushInterval) {
        IngestStats stats = stats(service, flusher);
        summaryWatcher.start();
        runnerLog.addAppender(summaryWatcher);
        runner = runnerOf(service, flusher, stats, statsInterval, flushInterval);
        runner.start();
        return stats;
    }

    private void send(Msg m) {
        subscriber.handler.accept(m.topic(), m.json());
    }

    /** 어느 입구로 들어왔는지 적고 진짜 처리를 한다 */
    private final class RecordingService extends TrackingService {
        final List<String> calls = new CopyOnWriteArrayList<>();
        final CountDownLatch judgeEntered = new CountDownLatch(1);
        volatile CountDownLatch holdJudge; // null 이 아니면 판정이 여기서 기다린다

        RecordingService(StateWriteMode mode) {
            super(TestMasterData.basic(), clock, repository, List.of(), mode, new StateChangeBuffer());
        }

        @Override
        public synchronized HandleResult handle(String topic, String payload) {
            calls.add("handle");
            return super.handle(topic, payload);
        }

        @Override
        public synchronized HandleResult handleState(String topic, String payload) {
            calls.add("handleState");
            return super.handleState(topic, payload);
        }

        @Override
        public void checkCommLost() {
            calls.add("checkCommLost");
            super.checkCommLost();
        }

        @Override
        public void markCommLost() { // 잠금 밖에서 기다린다: 잠금 안이면 stop 의 마지막 저장이 아니라 잠금에 막힌다
            calls.add("markCommLost");
            judgeEntered.countDown();
            CountDownLatch hold = holdJudge;
            if (hold != null) {
                try {
                    hold.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                holdJudge = null;
                super.markCommLost();
                order.add("judged");
                return;
            }
            super.markCommLost();
        }
    }

    /** 건별 저장(immediate)과 묶음 저장(batch)을 적어 둔다 */
    private final class FakeRepository implements TrackingRepository {
        final List<String> saved = new CopyOnWriteArrayList<>();
        volatile EquipmentState lastEquipment;

        @Override
        public void saveVehicle(Vehicle vehicle, WorkOrderEvent event) {
        }

        @Override
        public void saveEquipment(EquipmentState state, EquipmentEvent event) {
            saved.add("equipment " + state.equipId());
        }

        @Override
        public void saveLine(LineState state) {
            saved.add("line " + state.zoneId());
        }

        @Override
        public void saveAgv(AgvStatus status) {
            saved.add("agv " + status.agvId());
        }

        @Override
        public void saveEquipmentStates(List<EquipmentState> states) {
            order.add("save");
            lastEquipment = states.get(states.size() - 1);
        }

        @Override
        public TrackingSnapshot loadAll() {
            return TrackingSnapshot.empty();
        }
    }

    private final class FakeSubscriber implements MessageSubscriber {
        volatile BiConsumer<String, String> handler;

        @Override
        public void subscribe(List<String> topicFilters, BiConsumer<String, String> h) {
            handler = h;
        }

        @Override
        public void close() {
            order.add("close");
        }
    }

    /** 트랜잭션을 열지 않는다(가짜 저장소라 필요 없다) */
    private static final class NoTransactions implements PlatformTransactionManager {
        @Override
        public TransactionStatus getTransaction(TransactionDefinition definition) {
            return new SimpleTransactionStatus();
        }

        @Override
        public void commit(TransactionStatus status) {
        }

        @Override
        public void rollback(TransactionStatus status) {
        }
    }
}
