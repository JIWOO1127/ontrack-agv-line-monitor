package com.sfaas3.team3.tracking.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.sfaas3.team3.tracking.domain.AgvStatus;
import com.sfaas3.team3.tracking.domain.EquipState;
import com.sfaas3.team3.tracking.domain.EquipmentEvent;
import com.sfaas3.team3.tracking.domain.EquipmentState;
import com.sfaas3.team3.tracking.domain.LineState;
import com.sfaas3.team3.tracking.domain.Vehicle;
import com.sfaas3.team3.tracking.domain.WorkOrderEvent;
import com.sfaas3.team3.tracking.repository.TrackingRepository;
import com.sfaas3.team3.tracking.repository.TrackingSnapshot;
import com.sfaas3.team3.tracking.service.StateFlusher.Result;
import com.sfaas3.team3.tracking.support.Messages;
import com.sfaas3.team3.tracking.support.Messages.Msg;
import com.sfaas3.team3.tracking.support.MutableClock;
import com.sfaas3.team3.tracking.support.TestMasterData;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.support.SimpleTransactionStatus;

/**
 * #24 (계획 PR2 2-c-1): 주기 묶음 저장기. 가짜 저장소와 가짜 트랜잭션 관리자로 부른 횟수·순서·실패 처리를 본다.
 * 한 행 실패(savepoint)와 따로 쓰는 키는 실제 PostgreSQL 이 필요해서 2-c-2 에서 Postgres 테스트로 본다.
 */
class StateFlusherTest {

    private static final String EQUIP = "S2-EQ1";
    private static final String ZONE = "BF";
    private static final String AGV = "AGV-B01";

    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-09T01:00:00Z"));
    private final Messages msg = new Messages(clock);
    private final FakeRepository repository = new FakeRepository();
    private final CountingTransactions transactions = new CountingTransactions();
    private TrackingService service = batchService(new StateChangeBuffer());
    private StateFlusher flusher = new StateFlusher(service, repository, transactions, clock,
            StateFlusher.DEFAULT_WARN_EVERY);

    private final Logger flusherLog = (Logger) LoggerFactory.getLogger(StateFlusher.class);
    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
    private final ExecutorService pool = Executors.newFixedThreadPool(2);

    @BeforeEach
    void setUp() {
        logs.start();
        flusherLog.addAppender(logs);
    }

    @AfterEach
    void tearDown() {
        flusherLog.detachAppender(logs);
        repository.release.countDown(); // 실패한 테스트가 저장소에 멈춘 스레드를 남기지 않게
        pool.shutdownNow();
    }

    @Test
    void 상태_3종과_이력_1건은_묶음_메서드_각_1번_커밋_1번이다() {
        handleState(msg.equipStatus(EQUIP, "RUN")); // 처음 받은 상태라 이력 1건
        handleState(msg.lineStatus(ZONE, "RUN", 1, 2));
        handleState(msg.agvState(AGV, 1));
        clock.advance(Duration.ofMillis(300));

        assertThat(flusher.flush()).isEqualTo(Result.OK);

        // 순서: 이력 → 설비 → 라인 → AGV (계획 PR2 "바뀌는 길")
        assertThat(repository.calls).containsExactly(
                "events [" + EQUIP + "]", "equipments [" + EQUIP + "]", "lines [" + ZONE + "]", "agvs [" + AGV + "]");
        assertThat(transactions.begun.get()).isEqualTo(1);
        assertThat(transactions.committed.get()).isEqualTo(1);
        assertThat(transactions.rolledBack.get()).isZero();
        StateFlushStats.Snapshot stats = flusher.stats();
        assertThat(stats.flushN()).isEqualTo(1);
        assertThat(stats.flushOk()).isEqualTo(1);
        assertThat(List.of(stats.rowsEquip(), stats.rowsLine(), stats.rowsAgv(), stats.rowsEvent()))
                .containsExactly(1L, 1L, 1L, 1L);
        assertThat(stats.saveLatency().total()).isEqualTo(3); // 상태 행마다 1개(이력은 넣지 않는다)
        assertThat(stats.saveLatency().maxSeconds()).isEqualTo("0.3");
        assertThat(stats.pendingKeys()).isZero();
        assertThat(stats.pendingEvents()).isZero();
    }

    @Test
    void 바뀐_것이_없으면_저장소와_트랜잭션을_부르지_않는다() {
        assertThat(flusher.flush()).isEqualTo(Result.EMPTY);

        handleState(msg.equipStatus(EQUIP, "RUN"));
        flusher.flush();
        repository.calls.clear();
        int begun = transactions.begun.get();

        assertThat(flusher.flush()).isEqualTo(Result.EMPTY); // 꺼낸 뒤 새 값이 없다

        assertThat(repository.calls).isEmpty();
        assertThat(transactions.begun.get()).isEqualTo(begun);
        assertThat(flusher.stats().flushN()).isEqualTo(1); // DB 를 부르지 않은 flush 는 세지 않는다
    }

    @Test
    void 일시_실패하면_다음_flush에_새_값만_쓰고_save_lat에_기다린_시간이_들어간다() {
        handleState(msg.equipStatus(EQUIP, "RUN"));
        repository.failNext.set(1);

        assertThat(flusher.flush()).isEqualTo(Result.FAILED);

        StateFlushStats.Snapshot failed = flusher.stats();
        assertThat(failed.flushFail()).isEqualTo(1);
        assertThat(failed.failTransient()).isEqualTo(1);
        assertThat(failed.failStreak()).isEqualTo(1);
        assertThat(failed.pendingKeys()).isEqualTo(1); // 되돌렸다
        assertThat(failed.pendingEvents()).isEqualTo(1);
        assertThat(failed.saveLatency().total()).isZero(); // 커밋하지 못한 행은 기록하지 않는다
        assertThat(transactions.rolledBack.get()).isEqualTo(1);

        clock.advance(Duration.ofSeconds(1));
        handleState(msg.equipStatus(EQUIP, "IDLE")); // 그 사이 새 값
        clock.advance(Duration.ofSeconds(1));

        assertThat(flusher.flush()).isEqualTo(Result.OK);

        assertThat(repository.savedEquipments).extracting(EquipmentState::state)
                .containsExactly(EquipState.IDLE); // 옛 값(RUN)은 쓰지 않는다
        assertThat(repository.savedEvents).extracting(EquipmentEvent::from, EquipmentEvent::to)
                .containsExactly(tuple(null, EquipState.RUN), tuple(EquipState.RUN, EquipState.IDLE));
        StateFlushStats.Snapshot ok = flusher.stats();
        assertThat(ok.saveLatency().total()).isEqualTo(1);
        assertThat(ok.saveLatency().maxSeconds()).isEqualTo("2"); // 처음 표시부터 커밋까지 기다린 2초
        assertThat(ok.failStreak()).isZero();
    }

    @Test
    void 연속_실패_WARN은_1번째와_31번째에만_남고_회복하면_INFO와_연속_실패_0이다() {
        handleState(msg.equipStatus(EQUIP, "RUN"));
        repository.failNext.set(Integer.MAX_VALUE);

        for (int i = 1; i <= 30; i++) {
            assertThat(flusher.flush()).isEqualTo(Result.FAILED);
            assertThat(lines(Level.WARN)).as("%d번째 실패 뒤", i).hasSize(1);
        }
        flusher.flush(); // 31번째
        assertThat(lines(Level.WARN)).hasSize(2);
        assertThat(lines(Level.WARN).get(1)).contains("streak=31");
        assertThat(flusher.stats().failStreak()).isEqualTo(31);
        assertThat(flusher.stats().failTransient()).isEqualTo(31);

        repository.failNext.set(0);
        clock.advance(Duration.ofSeconds(31));
        assertThat(flusher.flush()).isEqualTo(Result.OK);

        assertThat(lines(Level.INFO)).singleElement().asString().contains("streak=31").contains("31s");
        assertThat(flusher.stats().failStreak()).isZero();
        assertThat(lines(Level.WARN)).hasSize(2);
    }

    @Test
    void 실패_중에도_이력_순서가_유지된다() {
        handleState(msg.equipStatus(EQUIP, "RUN"));
        repository.failNext.set(1);
        flusher.flush();

        clock.advance(Duration.ofSeconds(1));
        handleState(msg.equipStatus(EQUIP, "IDLE"));
        repository.failNext.set(1);
        flusher.flush();

        clock.advance(Duration.ofSeconds(1));
        handleState(msg.equipStatus(EQUIP, "FAULT"));
        assertThat(flusher.flush()).isEqualTo(Result.OK);

        assertThat(repository.savedEvents).extracting(EquipmentEvent::from, EquipmentEvent::to).containsExactly(
                tuple(null, EquipState.RUN), tuple(EquipState.RUN, EquipState.IDLE),
                tuple(EquipState.IDLE, EquipState.FAULT)); // 되돌린 이력이 새 이력보다 앞
    }

    @Test
    void flush_두_개가_동시에_불려도_겹치지_않는다() throws Exception {
        handleState(msg.equipStatus(EQUIP, "RUN"));
        repository.blockFirstCall = true;
        Future<Result> first = pool.submit(flusher::flush);
        assertThat(repository.entered.await(5, TimeUnit.SECONDS)).isTrue(); // 첫 flush 가 저장소 안에서 멈춤

        clock.advance(Duration.ofSeconds(1));
        handleState(msg.equipStatus(EQUIP, "IDLE")); // 두 번째 flush 가 쓸 것
        Thread[] second = new Thread[1];
        Future<Result> secondResult = pool.submit(() -> {
            second[0] = Thread.currentThread();
            return flusher.flush();
        });
        waitUntilWaitingOrDone(second, secondResult);

        assertThat(repository.maxInside.get()).isEqualTo(1);
        repository.release.countDown();
        assertThat(first.get(5, TimeUnit.SECONDS)).isEqualTo(Result.OK);
        assertThat(secondResult.get(5, TimeUnit.SECONDS)).isEqualTo(Result.OK);
        assertThat(repository.maxInside.get()).isEqualTo(1); // 저장소 안에 두 flush 가 같이 있었던 적이 없다
    }

    @Test
    void 저장_중에_들어온_새_값은_서비스를_막지_않고_다음_flush에_나온다() throws Exception {
        handleState(msg.equipStatus(EQUIP, "RUN"));
        repository.blockFirstCall = true;
        Future<Result> first = pool.submit(flusher::flush);
        assertThat(repository.entered.await(5, TimeUnit.SECONDS)).isTrue();

        clock.advance(Duration.ofSeconds(1));
        Msg fault = msg.equipStatus(EQUIP, "FAULT");
        Future<HandleResult> during = pool.submit(() -> service.handleState(fault.topic(), fault.json()));
        // DB 쓰는 동안 서비스 잠금을 잡고 있으면 여기서 멈춘다
        assertThat(during.get(2, TimeUnit.SECONDS).status()).isEqualTo(HandleResult.Status.ACCEPTED);

        repository.release.countDown();
        assertThat(first.get(5, TimeUnit.SECONDS)).isEqualTo(Result.OK);
        assertThat(repository.savedEquipments).extracting(EquipmentState::state).containsExactly(EquipState.RUN);

        assertThat(flusher.flush()).isEqualTo(Result.OK);
        assertThat(repository.savedEquipments).extracting(EquipmentState::state)
                .containsExactly(EquipState.RUN, EquipState.FAULT);
    }

    /** 이력 큐 상한을 넘어 버릴 때 WARN 은 저장 실패와 같은 간격(첫 번째와 그 뒤 30번마다). 2-b 에서 미룬 것 */
    @Test
    void 이력을_버리면_WARN을_첫_번째와_31번째에_남기고_멈췄다_다시_버리면_다시_남긴다() {
        service = batchService(new StateChangeBuffer(1)); // 상한 1: 새 이력이 들어올 때마다 1건씩 버린다
        flusher = new StateFlusher(service, repository, transactions, clock, StateFlusher.DEFAULT_WARN_EVERY);
        repository.failNext.set(Integer.MAX_VALUE); // DB 가 계속 실패: 이력이 쌓인다

        handleState(msg.equipStatus(EQUIP, "RUN"));
        flusher.flush(); // 아직 버리지 않았다
        assertThat(dropWarnings()).isEmpty();
        for (int i = 1; i <= 31; i++) {
            clock.advance(Duration.ofSeconds(1));
            handleState(msg.equipStatus(EQUIP, i % 2 == 1 ? "IDLE" : "RUN")); // 바뀔 때마다 이력 1건 → 1건 버림
            flusher.flush();
            assertThat(dropWarnings()).as("%d번째로 버린 뒤", i).hasSize(i < 31 ? 1 : 2);
        }
        assertThat(service.stateEventsDropped()).isEqualTo(31);
        assertThat(flusher.stats().eventsDropped()).isEqualTo(31);

        flusher.flush(); // 이번에는 버리지 않았다: 연속이 끊긴다
        clock.advance(Duration.ofSeconds(1));
        handleState(msg.equipStatus(EQUIP, "RUN")); // 마지막이 IDLE(i=31)이라 RUN 으로 바꿔 이력 1건
        flusher.flush();
        assertThat(dropWarnings()).hasSize(3);
    }

    @Test
    void 종료_저장이_실패하면_ERROR에_남은_수를_남긴다() {
        handleState(msg.equipStatus(EQUIP, "RUN"));
        handleState(msg.lineStatus(ZONE, "RUN", 1, 2));
        handleState(msg.agvState(AGV, 1));
        repository.failNext.set(1);

        assertThat(flusher.flushFinal()).isFalse();

        assertThat(lines(Level.ERROR)).singleElement().asString()
                .contains("pending_keys=3").contains("pending_events=1");
    }

    @Test
    void 종료_저장이_성공하면_true이고_ERROR가_없다() {
        handleState(msg.equipStatus(EQUIP, "RUN"));

        assertThat(flusher.flushFinal()).isTrue();

        assertThat(repository.savedEquipments).hasSize(1);
        assertThat(lines(Level.ERROR)).isEmpty();
    }

    // ---------- #27: TransactionSystemException(롤백·커밋 실패)의 판정 ----------

    /** 측정(2026-12-11, DB 끄기)에서 본 모양: 롤백 실패의 getCause() 는 "닫힌 커넥션", 진짜 원인은 applicationException */
    @Test
    void 롤백_실패의_applicationException이_연결_오류면_연결_오류로_본다() {
        TransactionSystemException rollbackFailed = new TransactionSystemException("가짜: 롤백 실패",
                new SQLException("가짜: 닫힌 커넥션")); // SQLState 없음
        rollbackFailed.initApplicationException(new DataAccessResourceFailureException("가짜: 쓰는 중 끊김",
                new SQLException("가짜", "08006")));

        assertThat(StateFlusher.isTransientOrConnection(rollbackFailed)).isTrue();
        assertThat(StateFlusher.isTransientOrConnection(new IllegalStateException("한 겹 더", rollbackFailed))).isTrue();
    }

    @Test
    void applicationException의_SQLState만_있어도_같은_규칙으로_본다() {
        TransactionSystemException rollbackFailed = new TransactionSystemException("가짜: 롤백 실패");
        rollbackFailed.initApplicationException(new IllegalStateException("가짜", new SQLException("가짜", "57P01")));

        assertThat(StateFlusher.isTransientOrConnection(rollbackFailed)).isTrue();
    }

    @Test
    void applicationException이_제약_위반이면_연결_오류가_아니다() {
        TransactionSystemException rollbackFailed = new TransactionSystemException("가짜: 롤백 실패");
        rollbackFailed.initApplicationException(new DataIntegrityViolationException("가짜",
                new SQLException("가짜", "22001")));

        assertThat(StateFlusher.isTransientOrConnection(rollbackFailed)).isFalse();
    }

    @Test
    void 원인이_없는_TransactionSystemException은_연결_오류가_아니다() {
        assertThat(StateFlusher.isTransientOrConnection(new TransactionSystemException("가짜: 원인 없음"))).isFalse();
        assertThat(StateFlusher.isTransientOrConnection(new TransactionSystemException("가짜: 원인 없음",
                new SQLException("가짜: SQLState 없음")))).isFalse();
    }

    /** 메시지가 연결 오류처럼 보여도 예외 종류와 SQLState 가 아니면 보지 않는다 */
    @Test
    void 메시지_문자열로는_판정하지_않는다() {
        TransactionSystemException rollbackFailed = new TransactionSystemException("Connection is closed");
        rollbackFailed.initApplicationException(new IllegalStateException("connection refused, I/O error, timeout"));

        assertThat(StateFlusher.isTransientOrConnection(rollbackFailed)).isFalse();
    }

    @Test
    void applicationException이_겹치거나_서로를_가리켜도_끝난다() {
        TransactionSystemException outer = new TransactionSystemException("가짜: 바깥");
        TransactionSystemException inner = new TransactionSystemException("가짜: 안");
        outer.initApplicationException(inner);
        inner.initApplicationException(new SQLException("가짜", "08003"));
        assertThat(StateFlusher.isTransientOrConnection(outer)).isTrue();

        TransactionSystemException a = new TransactionSystemException("가짜: a");
        TransactionSystemException b = new TransactionSystemException("가짜: b");
        a.initApplicationException(b);
        b.initApplicationException(a); // 서로를 가리킨다
        assertThat(StateFlusher.isTransientOrConnection(a)).isFalse();
    }

    /** 원인 없는 TransactionSystemException: 실패로 세고, 따로 WARN 을 처음 1번과 그 뒤 30번마다 남긴다 */
    @Test
    void 원인_없는_TransactionSystemException은_실패로_세고_WARN을_1번째와_31번째에_남긴다() {
        flusher = new StateFlusher(service, repository, transactions, clock, StateFlusher.DEFAULT_WARN_EVERY,
                1000); // 이 테스트에서는 안전장치까지 가지 않게
        repository.failWith = new TransactionSystemException("가짜: 원인 없음");
        handleState(msg.equipStatus(EQUIP, "RUN"));

        for (int i = 1; i <= 31; i++) {
            assertThat(flusher.flush()).isEqualTo(Result.FAILED);
        }

        assertThat(flusher.stats().flushFail()).isEqualTo(31);
        assertThat(noCauseWarnings()).hasSize(2);
        assertThat(noCauseWarnings().get(0)).contains("tx_no_cause_count=1");
        assertThat(noCauseWarnings().get(1)).contains("tx_no_cause_count=31");
    }

    @Test
    void 원인이_있는_롤백_실패와_다른_실패에는_원인_없음_WARN을_남기지_않는다() {
        TransactionSystemException withCause = new TransactionSystemException("가짜: 롤백 실패");
        withCause.initApplicationException(new DataAccessResourceFailureException("가짜: 쓰는 중 끊김"));
        handleState(msg.equipStatus(EQUIP, "RUN"));

        repository.failWith = withCause;
        assertThat(flusher.flush()).isEqualTo(Result.FAILED);
        repository.failWith = new IllegalStateException("가짜: 다른 실패");
        assertThat(flusher.flush()).isEqualTo(Result.FAILED);

        assertThat(noCauseWarnings()).isEmpty();
    }

    @Test
    void 원인_없음_WARN은_성공하면_다시_1번째부터_센다() {
        flusher = new StateFlusher(service, repository, transactions, clock, StateFlusher.DEFAULT_WARN_EVERY, 1000);
        handleState(msg.equipStatus(EQUIP, "RUN"));
        repository.failWith = new TransactionSystemException("가짜: 원인 없음");
        flusher.flush();
        flusher.flush();
        repository.failWith = null;
        assertThat(flusher.flush()).isEqualTo(Result.OK);

        clock.advance(Duration.ofSeconds(1));
        handleState(msg.equipStatus(EQUIP, "IDLE"));
        repository.failWith = new TransactionSystemException("가짜: 원인 없음");
        flusher.flush();

        assertThat(noCauseWarnings()).hasSize(2); // 1번째, 성공 뒤 다시 1번째
        assertThat(noCauseWarnings().get(1)).contains("tx_no_cause_count=1");
    }

    // ---------- 도우미 ----------

    private TrackingService batchService(StateChangeBuffer buffer) {
        return new TrackingService(TestMasterData.basic(), clock, repository, List.of(), StateWriteMode.BATCH, buffer);
    }

    private void handleState(Msg m) {
        assertThat(service.handleState(m.topic(), m.json()).status()).isEqualTo(HandleResult.Status.ACCEPTED);
    }

    private List<String> lines(Level level) {
        return logs.list.stream().filter(e -> e.getLevel() == level).map(ILoggingEvent::getFormattedMessage).toList();
    }

    private List<String> noCauseWarnings() {
        return lines(Level.WARN).stream().filter(l -> l.contains("tx_no_cause_count=")).toList();
    }

    private List<String> dropWarnings() {
        return lines(Level.WARN).stream().filter(l -> l.contains("events_dropped")).toList();
    }

    /** 두 번째 flush 가 잠금을 기다리는 상태(BLOCKED·WAITING)가 되거나, 끝나 버릴 때까지 기다린다 */
    private static void waitUntilWaitingOrDone(Thread[] thread, Future<?> done) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline && !done.isDone()) {
            Thread t = thread[0];
            if (t != null && (t.getState() == Thread.State.BLOCKED || t.getState() == Thread.State.WAITING)) {
                return;
            }
            Thread.sleep(5);
        }
    }

    /** 저장한 행과 부른 순서를 적는 가짜 저장소. 실패와 멈춤을 넣을 수 있다 */
    static final class FakeRepository implements TrackingRepository {
        final List<String> calls = new CopyOnWriteArrayList<>();
        final List<EquipmentState> savedEquipments = new CopyOnWriteArrayList<>();
        final List<EquipmentEvent> savedEvents = new CopyOnWriteArrayList<>();
        /** 앞으로 실패할 호출 수. 실패한 호출은 적지 않는다 */
        final AtomicInteger failNext = new AtomicInteger();
        final AtomicInteger inside = new AtomicInteger();
        final AtomicInteger maxInside = new AtomicInteger();
        volatile boolean blockFirstCall;
        /** null 이 아니면 모든 호출이 이 예외로 실패한다(#27) */
        volatile RuntimeException failWith;
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);

        @Override
        public void saveEquipmentEvents(List<EquipmentEvent> events) {
            enter("events " + events.stream().map(EquipmentEvent::equipId).toList());
            savedEvents.addAll(events);
        }

        @Override
        public void saveEquipmentStates(List<EquipmentState> states) {
            enter("equipments " + states.stream().map(EquipmentState::equipId).toList());
            savedEquipments.addAll(states);
        }

        @Override
        public void saveLineStates(List<LineState> states) {
            enter("lines " + states.stream().map(LineState::zoneId).toList());
        }

        @Override
        public void saveAgvStates(List<AgvStatus> states) {
            enter("agvs " + states.stream().map(AgvStatus::agvId).toList());
        }

        private void enter(String call) {
            maxInside.accumulateAndGet(inside.incrementAndGet(), Math::max);
            try {
                if (blockFirstCall) {
                    blockFirstCall = false;
                    entered.countDown();
                    await(release);
                }
                if (failWith != null) {
                    throw failWith;
                }
                if (failNext.getAndUpdate(n -> n > 0 ? n - 1 : 0) > 0) {
                    throw new TransientDataAccessResourceException("DB 잠시 끊김(가짜)");
                }
                calls.add(call);
            } finally {
                inside.decrementAndGet();
            }
        }

        private static void await(CountDownLatch latch) {
            try {
                latch.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }

        // 건별 저장은 batch 모드에서 부르면 안 된다
        @Override
        public void saveVehicle(Vehicle vehicle, WorkOrderEvent event) {
            throw new IllegalStateException("부르면 안 된다");
        }

        @Override
        public void saveEquipment(EquipmentState state, EquipmentEvent event) {
            throw new IllegalStateException("부르면 안 된다");
        }

        @Override
        public void saveLine(LineState state) {
            throw new IllegalStateException("부르면 안 된다");
        }

        @Override
        public void saveAgv(AgvStatus status) {
            throw new IllegalStateException("부르면 안 된다");
        }

        @Override
        public TrackingSnapshot loadAll() {
            return TrackingSnapshot.empty();
        }
    }

    /** 트랜잭션을 연 수·커밋 수·롤백 수만 센다 */
    static final class CountingTransactions implements PlatformTransactionManager {
        final AtomicInteger begun = new AtomicInteger();
        final AtomicInteger committed = new AtomicInteger();
        final AtomicInteger rolledBack = new AtomicInteger();

        @Override
        public TransactionStatus getTransaction(TransactionDefinition definition) {
            begun.incrementAndGet();
            return new SimpleTransactionStatus();
        }

        @Override
        public void commit(TransactionStatus status) {
            committed.incrementAndGet();
        }

        @Override
        public void rollback(TransactionStatus status) {
            rolledBack.incrementAndGet();
        }
    }
}
