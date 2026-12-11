package com.sfaas3.team3.tracking.service;

import static com.sfaas3.team3.tracking.support.TrackingDb.count;
import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.sfaas3.team3.tracking.domain.EquipmentEvent;
import com.sfaas3.team3.tracking.repository.JdbcTrackingRepository;
import com.sfaas3.team3.tracking.service.StateFlusher.Result;
import com.sfaas3.team3.tracking.support.Messages;
import com.sfaas3.team3.tracking.support.Messages.Msg;
import com.sfaas3.team3.tracking.support.MutableClock;
import com.sfaas3.team3.tracking.support.RequiresDocker;
import com.sfaas3.team3.tracking.support.TestMasterData;
import com.sfaas3.team3.tracking.support.TrackingDb;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * #27: 쓰는 도중에 진짜 DB 를 끈다. 운영과 같은 조합(HikariCP + JdbcTransactionManager + postgres:17)으로 본다.
 *
 * <p>왜 따로 두나: 풀(HikariCP)은 연결 오류를 보면 그 커넥션을 닫힌 것으로 표시한다. 그래서 뒤따르는 롤백이
 * "닫힌 커넥션"으로 실패하고, 트랜잭션 관리자는 TransactionSystemException(롤백 실패)을 던진다. 진짜 원인(연결 오류)은
 * getCause() 가 아니라 getApplicationException() 쪽에 있다(측정 2026-12-11: DB 끄기 50번, 이 모양 42건).
 * DriverManagerDataSource 로는 이 모양이 나오지 않아 풀을 직접 만든다.
 *
 * <p>테스트마다 자기 임시 컨테이너를 띄운다(끄는 테스트가 다른 테스트의 DB 를 죽이지 않게). 컨테이너를 멈추는 장치는
 * 이 파일 안의 저장소 하위 클래스에만 있다. 운영 코드에는 테스트용 구멍이 없다.
 */
@RequiresDocker
class StateFlusherDbDownPostgresTest {

    private static final String EQUIP = "S2-EQ1";
    private static final String ZONE = "BF";
    private static final String AGV = "AGV-B01";
    private static final String SAFETY_NET = "안전장치";

    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-11T01:00:00Z"));
    private final Messages msg = new Messages(clock);
    private PostgreSQLContainer pg;
    private HikariDataSource pool;
    private JdbcTemplate jdbc;
    private HookRepository repository;
    private RecordingTransactionManager transactions;
    private TrackingService service;

    private final Logger flusherLog = (Logger) LoggerFactory.getLogger(StateFlusher.class);
    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();

    @BeforeEach
    void setUp() {
        pg = TrackingDb.container();
        pg.start(); // 테스트마다 새 임시 컨테이너
        TrackingDb.migrate(pg);
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(pg.getJdbcUrl());
        config.setUsername(pg.getUsername());
        config.setPassword(pg.getPassword());
        config.setMaximumPoolSize(2);
        config.setConnectionTimeout(500); // DB 가 꺼진 뒤 커넥션을 오래 기다리지 않게(테스트 시간)
        config.setValidationTimeout(250);
        pool = new HikariDataSource(config);
        jdbc = new JdbcTemplate(pool);
        repository = new HookRepository(jdbc);
        transactions = new RecordingTransactionManager(pool);
        service = new TrackingService(TestMasterData.basic(), clock, repository, List.of(), StateWriteMode.BATCH,
                new StateChangeBuffer());
        logs.start();
        flusherLog.addAppender(logs);
    }

    @AfterEach
    void tearDown() {
        flusherLog.detachAppender(logs);
        pool.close();
        pg.stop(); // 이미 멈췄어도 괜찮다
    }

    @Test
    void 쓰는_도중_DB가_꺼지면_롤백_실패도_연결_오류로_보고_행마다_가려내지_않는다() {
        // isolateAfter=1: 연결 오류가 아니라고 판정하면 첫 실패에서 바로 안전장치를 탄다
        StateFlusher flusher = new StateFlusher(service, repository, transactions, clock,
                StateFlusher.DEFAULT_WARN_EVERY, 1);
        sendThree();
        repository.beforeEvents = pg::stop; // 트랜잭션을 열고 이력을 쓰기 직전에 DB 를 끈다

        assertThat(flusher.flush()).isEqualTo(Result.FAILED);

        // 전제: 정말 "롤백 실패" 모양이 왔다. 진짜 원인은 getApplicationException() 에만 있다
        assertThat(transactions.rollbackFailures).hasSize(1);
        TransactionSystemException rollbackFailed = transactions.rollbackFailures.get(0);
        assertThat(rollbackFailed.getApplicationException()).isNotNull();
        assertThat(StateFlusher.isTransientOrConnection(rollbackFailed.getCause()))
                .as("getCause() 쪽만으로는 연결 오류인지 알 수 없다").isFalse();

        // 연결 오류로 봤으므로 안전장치(행마다 쓰기)를 타지 않는다
        assertThat(warnings(SAFETY_NET)).isEmpty();
        assertThat(transactions.begins.get()).as("행마다 쓰려고 트랜잭션을 한 번 더 열지 않는다").isEqualTo(1);
        assertThat(repository.eventCalls).hasSize(1);

        // 꺼낸 것은 되돌렸다
        StateFlushStats.Snapshot stats = flusher.stats();
        assertThat(stats.flushFail()).isEqualTo(1);
        assertThat(stats.pendingKeys()).isEqualTo(3);
        assertThat(stats.pendingEvents()).isEqualTo(1);
        assertThat(stats.keysSeparate()).isZero();
        assertThat(stats.rowsDropped()).isZero();
    }

    @Test
    void 정상이면_상태_3종과_이력을_커밋_1번으로_저장한다() {
        StateFlusher flusher = flusher();
        sendThree();

        assertThat(flusher.flush()).isEqualTo(Result.OK);

        assertRowsOnce();
        assertThat(transactions.commits.get()).isEqualTo(1);
        assertThat(transactions.rollbackFailures).isEmpty();
        assertThat(lines(Level.WARN)).isEmpty();
    }

    /** 커밋된 묶음이 한 번 더 와도 결과가 같다: 상태는 같은 행을 덮어쓰고, 이력은 ON CONFLICT 로 한 번만 남는다 */
    @Test
    void 같은_묶음을_두_번_써도_결과가_같다() {
        StateFlusher flusher = flusher();
        sendThree();
        StateBatch batch = service.drainStateChanges();
        service.requeueStateChanges(batch);
        assertThat(flusher.flush()).isEqualTo(Result.OK);
        String first = snapshot();

        service.requeueStateChanges(batch); // 같은 묶음을 다시 넣는다
        assertThat(flusher.flush()).isEqualTo(Result.OK);

        assertRowsOnce();
        assertThat(snapshot()).isEqualTo(first);
        assertThat(transactions.commits.get()).isEqualTo(2);
        assertThat(flusher.stats().rowsDropped()).isZero();
    }

    @Test
    void 빈_묶음이면_트랜잭션을_열지_않는다() {
        StateFlusher flusher = flusher();

        assertThat(flusher.flush()).isEqualTo(Result.EMPTY);

        assertThat(transactions.begins.get()).isZero();
        assertThat(repository.eventCalls).isEmpty();
        assertThat(count(jdbc, "equipment_state")).isZero();
        assertThat(flusher.stats().flushN()).isZero();
    }

    // ---------- 도우미 ----------

    private StateFlusher flusher() {
        return new StateFlusher(service, repository, transactions, clock, StateFlusher.DEFAULT_WARN_EVERY);
    }

    /** 설비·라인·AGV 1건씩. 설비는 상태 변화 이력 1건도 생긴다 */
    private void sendThree() {
        handleState(msg.equipStatus(EQUIP, "RUN"));
        handleState(msg.lineStatus(ZONE, "RUN", 1, 2));
        handleState(msg.agvState(AGV, 1));
    }

    private void assertRowsOnce() {
        assertThat(count(jdbc, "equipment_state")).isEqualTo(1);
        assertThat(count(jdbc, "line_state")).isEqualTo(1);
        assertThat(count(jdbc, "agv_state")).isEqualTo(1);
        assertThat(count(jdbc, "equipment_event")).isEqualTo(1);
    }

    /** 표 4개의 내용을 글자로. 두 번 쓴 뒤에도 같은지 비교한다 */
    private String snapshot() {
        return String.join("\n",
                jdbc.queryForList("SELECT e::text FROM equipment_state e ORDER BY 1", String.class).toString(),
                jdbc.queryForList("SELECT l::text FROM line_state l ORDER BY 1", String.class).toString(),
                jdbc.queryForList("SELECT a::text FROM agv_state a ORDER BY 1", String.class).toString(),
                jdbc.queryForList("SELECT equip_id || ':' || to_state || ':' || at::text FROM equipment_event "
                        + "ORDER BY 1", String.class).toString());
    }

    private void handleState(Msg m) {
        assertThat(service.handleState(m.topic(), m.json()).status()).isEqualTo(HandleResult.Status.ACCEPTED);
    }

    private List<String> warnings(String marker) {
        return lines(Level.WARN).stream().filter(l -> l.contains(marker)).toList();
    }

    private List<String> lines(Level level) {
        return logs.list.stream().filter(e -> e.getLevel() == level).map(ILoggingEvent::getFormattedMessage).toList();
    }

    /** 실제 저장소. 이력을 쓰기 직전에 한 번 끼어들 수 있다(DB 를 끄는 데 쓴다). 테스트에만 있다 */
    static final class HookRepository extends JdbcTrackingRepository {
        final List<List<String>> eventCalls = new CopyOnWriteArrayList<>();
        volatile Runnable beforeEvents;

        HookRepository(JdbcTemplate jdbc) {
            super(jdbc);
        }

        @Override
        public void saveEquipmentEvents(List<EquipmentEvent> events) {
            eventCalls.add(events.stream().map(EquipmentEvent::equipId).toList());
            Runnable hook = beforeEvents;
            if (hook != null) {
                beforeEvents = null; // 한 번만
                hook.run();
            }
            super.saveEquipmentEvents(events);
        }
    }

    /** 운영과 같은 트랜잭션 관리자. 트랜잭션을 열려고 한 수, 커밋 수, 롤백이 실패하며 던진 예외를 적는다 */
    static final class RecordingTransactionManager extends JdbcTransactionManager {
        final AtomicInteger begins = new AtomicInteger();
        final AtomicInteger commits = new AtomicInteger();
        final List<TransactionSystemException> rollbackFailures = new CopyOnWriteArrayList<>();

        RecordingTransactionManager(DataSource dataSource) {
            super(dataSource);
        }

        @Override
        protected void doBegin(Object transaction, TransactionDefinition definition) {
            begins.incrementAndGet(); // 커넥션을 못 얻어 실패해도 센다
            super.doBegin(transaction, definition);
        }

        @Override
        protected void doCommit(DefaultTransactionStatus status) {
            commits.incrementAndGet();
            super.doCommit(status);
        }

        @Override
        protected void doRollback(DefaultTransactionStatus status) {
            try {
                super.doRollback(status);
            } catch (TransactionSystemException e) {
                rollbackFailures.add(e); // applicationException 은 TransactionTemplate 이 이 뒤에 붙인다(같은 객체)
                throw e;
            }
        }
    }
}
