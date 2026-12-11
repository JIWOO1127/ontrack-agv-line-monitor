package com.sfaas3.team3.tracking.service;

import static com.sfaas3.team3.tracking.support.TrackingDb.count;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.sfaas3.team3.tracking.domain.AgvStatus;
import com.sfaas3.team3.tracking.domain.EquipmentEvent;
import com.sfaas3.team3.tracking.domain.LineCondition;
import com.sfaas3.team3.tracking.domain.LineState;
import com.sfaas3.team3.tracking.repository.JdbcTrackingRepository;
import com.sfaas3.team3.tracking.service.StateFlusher.Result;
import com.sfaas3.team3.tracking.support.Messages;
import com.sfaas3.team3.tracking.support.Messages.Msg;
import com.sfaas3.team3.tracking.support.MutableClock;
import com.sfaas3.team3.tracking.support.RequiresDocker;
import com.sfaas3.team3.tracking.support.TestMasterData;
import com.sfaas3.team3.tracking.support.TrackingDb;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.InvalidDataAccessApiUsageException;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * #25 (계획 PR2 2-c-2): 한 행 실패(savepoint)와 따로 쓰는 키를 실제 PostgreSQL 17 + 운영 마이그레이션으로 본다.
 * 운영과 같은 종류의 트랜잭션 관리자(JdbcTransactionManager)를 쓴다. 방식은 JdbcStateBatchPostgresTest 와 같다.
 * agv_state.last_node_id 는 varchar(40)(V2:139)이고 검사기는 길이를 보지 않는다(#20): 41자면 그 행만 실패한다.
 */
@Testcontainers
@RequiresDocker
class StateFlusherPostgresTest {

    private static final String LONG_NODE = "N".repeat(41);

    @Container
    static final PostgreSQLContainer PG = TrackingDb.container();

    private static JdbcTemplate jdbc;

    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-09T01:00:00Z"));
    private final Messages msg = new Messages(clock);
    private RecordingRepository repository;
    private CountingTransactionManager transactions;
    private TrackingService service;
    private StateFlusher flusher;
    private long headerId;

    private final Logger flusherLog = (Logger) LoggerFactory.getLogger(StateFlusher.class);
    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();

    @BeforeAll
    static void migrate() {
        jdbc = TrackingDb.migrate(PG);
    }

    @BeforeEach
    void setUp() {
        TrackingDb.clear(jdbc);
        repository = new RecordingRepository(jdbc);
        transactions = new CountingTransactionManager(jdbc.getDataSource());
        service = new TrackingService(TestMasterData.basic(), clock, repository, List.of(), StateWriteMode.BATCH,
                new StateChangeBuffer());
        flusher = new StateFlusher(service, repository, transactions, clock, StateFlusher.DEFAULT_WARN_EVERY);
        logs.start();
        flusherLog.addAppender(logs);
    }

    @AfterEach
    void tearDown() {
        flusherLog.detachAppender(logs);
    }

    /** 확인 필요 2 (계획 PR2): 이 트랜잭션 관리자에서 NESTED 가 savepoint 로 동작하는가 */
    @Test
    void NESTED_안에서_실패하면_그_부분만_되돌리고_바깥_트랜잭션은_커밋된다() {
        TransactionTemplate outer = new TransactionTemplate(transactions);
        TransactionTemplate nested = new TransactionTemplate(transactions);
        nested.setPropagationBehavior(TransactionDefinition.PROPAGATION_NESTED);
        JdbcTrackingRepository plain = new JdbcTrackingRepository(jdbc);

        outer.executeWithoutResult(s -> {
            plain.saveLineStates(List.of(new LineState("BF", LineCondition.RUN, 1, 2, null, clock.instant(),
                    clock.instant())));
            assertThatThrownBy(() -> nested.executeWithoutResult(n -> plain.saveAgvStates(List.of(agv(LONG_NODE)))))
                    .isInstanceOf(DataIntegrityViolationException.class);
            plain.saveAgvStates(List.of(agv("N-OK"))); // savepoint 로 되돌렸으므로 같은 트랜잭션을 계속 쓸 수 있다
        });

        assertThat(count(jdbc, "line_state")).isEqualTo(1); // savepoint 앞에서 쓴 행도 남는다
        assertThat(jdbc.queryForObject("SELECT last_node_id FROM agv_state", String.class)).isEqualTo("N-OK");
        assertThat(transactions.commits.get()).isEqualTo(1);
    }

    @Test
    void 세_행_중_한_행이_길이를_넘으면_두_행은_저장하고_한_행만_버린다() {
        sendAgvs("N-1", LONG_NODE, "N-3");

        assertThat(flusher.flush()).isEqualTo(Result.OK);

        assertThat(jdbc.queryForList("SELECT agv_id FROM agv_state ORDER BY agv_id", String.class))
                .containsExactly("AGV-B01", "AGV-B03");
        StateFlushStats.Snapshot stats = flusher.stats();
        assertThat(stats.rowsDropped()).isEqualTo(1);
        assertThat(stats.rowsAgv()).isEqualTo(2);
        assertThat(stats.flushOk()).isEqualTo(1);
        assertThat(stats.flushFail()).isZero(); // 한 행 실패는 묶음 실패가 아니다
        assertThat(stats.keysSeparate()).isEqualTo(1);
        assertThat(stats.saveLatency().total()).isEqualTo(2); // 버린 행은 기록하지 않는다
        assertThat(lines(Level.ERROR)).singleElement().asString()
                .contains("table=agv_state").contains("key=AGV-B02").contains("sql_state=22001");
        assertThat(transactions.commits.get()).isEqualTo(1);
    }

    /** 한 행 실패 ERROR 도 다른 경고와 같은 규칙: 처음 1번, 그 뒤 30번마다. 본 묶음으로 돌아가면 다시 센다 */
    @Test
    void 같은_키가_계속_실패하면_ERROR는_1번째와_31번째에만_남고_돌아간_뒤_다시_실패하면_처음부터_센다() {
        for (int cycle = 1; cycle <= 31; cycle++) {
            clock.advance(Duration.ofSeconds(1));
            sendAgvs("N-" + cycle, LONG_NODE, "N-" + cycle);
            assertThat(flusher.flush()).isEqualTo(Result.OK);
            assertThat(lines(Level.ERROR)).as("%d번째 실패 뒤", cycle).hasSize(cycle < 31 ? 1 : 2);
        }
        assertThat(lines(Level.ERROR).get(1)).contains("key=AGV-B02").contains("count=31");
        assertThat(flusher.stats().rowsDropped()).isEqualTo(31); // ERROR 를 남기지 않은 실패도 센다

        clock.advance(Duration.ofSeconds(1));
        sendAgvs("N-32", "N-OK", "N-32"); // 정상 값: 본 묶음으로 돌아간다
        flusher.flush();
        assertThat(flusher.stats().keysSeparate()).isZero();

        clock.advance(Duration.ofSeconds(1));
        sendAgvs("N-33", LONG_NODE, "N-33"); // 다시 실패: 처음부터 세므로 바로 ERROR
        flusher.flush();
        assertThat(lines(Level.ERROR)).hasSize(3);
        assertThat(lines(Level.ERROR).get(2)).contains("count=1");

        clock.advance(Duration.ofSeconds(1));
        sendAgvs("N-34", LONG_NODE, "N-34"); // 새로 센 2번째: 남기지 않는다
        flusher.flush();
        assertThat(lines(Level.ERROR)).hasSize(3);
    }

    /** 이력 행을 버릴 때의 ERROR 도 같은 규칙. FAULT 는 alarm_code 가 필요하고, 다른 상태는 alarm_code 를 버린다(검사기) */
    @Test
    void 이력_행_ERROR도_처음_1번이고_설비가_본_묶음으로_돌아가면_다시_센다() {
        String longAlarm = "E".repeat(21);
        handleState(msg.equipStatus("S2-EQ1", "FAULT").with("alarm_code", longAlarm)); // 상태 행 + 이력 행 실패
        flusher.flush();
        assertThat(errors("equipment_event")).hasSize(1);
        assertThat(errors("equipment_state")).hasSize(1);

        clock.advance(Duration.ofSeconds(1));
        handleState(msg.equipStatus("S2-EQ1", "FAULT").with("alarm_code", longAlarm)); // 상태가 같아 이력 없음, 상태 행만 다시 실패
        flusher.flush();
        assertThat(errors("equipment_state")).hasSize(1); // 2번째: 남기지 않는다

        clock.advance(Duration.ofSeconds(1));
        handleState(msg.equipStatus("S2-EQ1", "RUN")); // 상태 행·이력(FAULT→RUN) 모두 성공 → 본 묶음으로
        flusher.flush();
        assertThat(flusher.stats().keysSeparate()).isZero();

        clock.advance(Duration.ofSeconds(1));
        handleState(msg.equipStatus("S2-EQ1", "FAULT").with("alarm_code", longAlarm)); // 다시 실패: 처음부터
        flusher.flush();
        assertThat(errors("equipment_event")).hasSize(2);
        assertThat(errors("equipment_state")).hasSize(2);
        assertThat(flusher.stats().rowsDropped()).isEqualTo(5); // 상태 3 + 이력 2
    }

    // ---------- 안전장치: 일시 오류가 아닌 묶음 전체 실패가 연속 N번(기본 3, 가정) ----------

    /** 검사기와 DB 가 모르는, DataIntegrityViolation 이 아닌 한 행 실패(예: 값 변환 오류)를 흉내 낸다 */
    @Test
    void 일시_오류가_아닌_실패가_연속_3번이면_행마다_써서_범인을_떼어_내고_나머지는_저장한다() {
        repository.agvRule = ids -> ids.contains("AGV-B02") ? new InvalidDataAccessApiUsageException("가짜: 이 행만 늘 실패") : null;

        for (int cycle = 1; cycle <= 2; cycle++) {
            clock.advance(Duration.ofSeconds(1));
            sendAgvs("N-" + cycle, "N-" + cycle, "N-" + cycle);
            assertThat(flusher.flush()).as("%d번째", cycle).isEqualTo(Result.FAILED);
        }
        assertThat(count(jdbc, "agv_state")).isZero();
        assertThat(warnings("isolate")).isEmpty();

        clock.advance(Duration.ofSeconds(1));
        sendAgvs("N-3", "N-3", "N-3");
        assertThat(flusher.flush()).isEqualTo(Result.OK); // 3번째: 행마다 써서 가려낸다

        assertThat(jdbc.queryForList("SELECT agv_id || ':' || last_node_id FROM agv_state ORDER BY agv_id",
                String.class)).containsExactly("AGV-B01:N-3", "AGV-B03:N-3");
        assertThat(warnings("isolate")).hasSize(1);
        assertThat(lines(Level.ERROR)).singleElement().asString().contains("key=AGV-B02").contains("sql_state=-");
        StateFlushStats.Snapshot stats = flusher.stats();
        assertThat(stats.flushFail()).isEqualTo(2);
        assertThat(stats.failNontransient()).isEqualTo(2);
        assertThat(stats.flushOk()).isEqualTo(1);
        assertThat(stats.rowsDropped()).isEqualTo(1);
        assertThat(stats.keysSeparate()).isEqualTo(1);

        clock.advance(Duration.ofSeconds(1));
        sendAgvs("N-4", "N-4", "N-4");
        repository.agvCalls.clear();
        assertThat(flusher.flush()).isEqualTo(Result.OK); // 다음 주기부터는 본 묶음 + 따로

        assertThat(repository.agvCalls.stream().map(Set::copyOf).toList())
                .containsExactly(Set.of("AGV-B01", "AGV-B03"), Set.of("AGV-B02"));
    }

    @Test
    void 일시_오류와_연결_실패에서는_행마다_가려내지_않는다() {
        assertNeverIsolates(new TransientDataAccessResourceException("가짜: 잠시 끊김"));
        setUp();
        assertNeverIsolates(new DataAccessResourceFailureException("가짜: 연결 실패")); // 분류는 NONTRANSIENT 지만 연결 오류
    }

    @Test
    void 일시_오류가_끼면_연속이_끊겨_처음부터_다시_센다() {
        RuntimeException suspect = new InvalidDataAccessApiUsageException("가짜: 범인 행");
        RuntimeException transientError = new TransientDataAccessResourceException("가짜: 잠시 끊김");
        List<RuntimeException> perCycle = List.of(suspect, suspect, transientError, suspect, suspect);
        for (RuntimeException e : perCycle) {
            clock.advance(Duration.ofSeconds(1));
            sendAgvs("N", "N", "N");
            repository.agvRule = ids -> e;
            assertThat(flusher.flush()).isEqualTo(Result.FAILED);
        }
        assertThat(repository.agvCalls).allSatisfy(ids -> assertThat(ids).hasSize(3)); // 아직 행마다 쓰지 않았다

        clock.advance(Duration.ofSeconds(1));
        sendAgvs("N", "N", "N");
        repository.agvRule = ids -> suspect;
        flusher.flush(); // 일시 오류 뒤 3번째 연속

        assertThat(repository.agvCalls).anySatisfy(ids -> assertThat(ids).hasSize(1));
    }

    @Test
    void 행마다_쓰기도_통째로_실패하면_되돌리고_다음에_다시_센다() {
        repository.agvRule = ids -> ids.size() > 1
                ? new InvalidDataAccessApiUsageException("가짜: 묶음 실패")
                : new DataAccessResourceFailureException("가짜: 행마다 쓰는 중 연결 끊김");

        for (int cycle = 1; cycle <= 3; cycle++) {
            clock.advance(Duration.ofSeconds(1));
            sendAgvs("N", "N", "N");
            assertThat(flusher.flush()).isEqualTo(Result.FAILED);
        }
        assertThat(repository.agvCalls).anySatisfy(ids -> assertThat(ids).hasSize(1)); // 3번째에 가려내기를 해 봤다
        assertThat(count(jdbc, "agv_state")).isZero();
        assertThat(flusher.stats().pendingKeys()).isEqualTo(3); // 되돌렸다
        assertThat(flusher.stats().keysSeparate()).isZero();
        assertThat(flusher.stats().flushFail()).isEqualTo(3);

        repository.agvCalls.clear();
        for (int cycle = 4; cycle <= 5; cycle++) {
            flusher.flush();
        }
        assertThat(repository.agvCalls).allSatisfy(ids -> assertThat(ids).hasSize(3)); // 가려내기 뒤 다시 1부터 센다
        flusher.flush(); // 6번째 = 새로 센 3번째
        assertThat(repository.agvCalls).anySatisfy(ids -> assertThat(ids).hasSize(1));
    }

    @Test
    void 가려내기까지의_횟수는_설정으로_바꾼다() {
        flusher = new StateFlusher(service, repository, transactions, clock, StateFlusher.DEFAULT_WARN_EVERY, 1);
        repository.agvRule = ids -> ids.contains("AGV-B02") ? new InvalidDataAccessApiUsageException("가짜: 이 행만 늘 실패") : null;
        sendAgvs("N", "N", "N");

        assertThat(flusher.flush()).isEqualTo(Result.OK); // 1번째 실패에서 바로 가려낸다

        assertThat(count(jdbc, "agv_state")).isEqualTo(2);
    }

    /** #27: 원인(applicationException) 없는 TransactionSystemException 은 연결 오류로 보지 않고 연속 실패로 센다 */
    @Test
    void 원인_없는_TransactionSystemException은_연속_실패로_세어_안전장치를_탄다() {
        flusher = new StateFlusher(service, repository, transactions, clock, StateFlusher.DEFAULT_WARN_EVERY, 2);
        repository.agvRule = ids -> ids.size() > 1 ? new TransactionSystemException("가짜: 원인 없음") : null;

        sendAgvs("N-1", "N-1", "N-1");
        assertThat(flusher.flush()).isEqualTo(Result.FAILED); // 1번째: 센다
        assertThat(warnings("isolate")).isEmpty();
        assertThat(flusher.flush()).isEqualTo(Result.OK);     // 2번째: 행마다 써서 저장

        assertThat(warnings("isolate")).hasSize(1);
        assertThat(warnings("tx_no_cause_count=")).singleElement().asString().contains("tx_no_cause_count=1");
        assertThat(count(jdbc, "agv_state")).isEqualTo(3);
    }

    /** 사용자 지시 "나": 계속 실패하는 키가 있어도 나머지는 매 주기 한 번의 묶음 저장으로 끝난다 */
    @Test
    void 한_키가_10주기_연속_실패해도_나머지_행은_매_주기_묶음_한_번으로_저장된다() {
        for (int cycle = 1; cycle <= 10; cycle++) {
            clock.advance(Duration.ofSeconds(1));
            sendAgvs("N-" + cycle, LONG_NODE, "N-" + cycle);
            repository.agvCalls.clear();

            assertThat(flusher.flush()).isEqualTo(Result.OK);

            List<Set<String>> calls = repository.agvCalls.stream().map(Set::copyOf).toList();
            if (cycle == 1) {
                // 첫 주기만: 묶음 실패 → 롤백 → 행마다 다시
                assertThat(calls).hasSize(4);
                assertThat(calls.get(0)).isEqualTo(Set.of("AGV-B01", "AGV-B02", "AGV-B03"));
                assertThat(calls.subList(1, 4)).containsExactlyInAnyOrder(
                        Set.of("AGV-B01"), Set.of("AGV-B02"), Set.of("AGV-B03"));
            } else {
                // 본 묶음(그 키 없음) 1번 + 따로 쓰는 키 1번
                assertThat(calls).as("%d주기", cycle)
                        .containsExactly(Set.of("AGV-B01", "AGV-B03"), Set.of("AGV-B02"));
            }
            assertThat(jdbc.queryForList("SELECT last_node_id FROM agv_state ORDER BY agv_id", String.class))
                    .containsExactly("N-" + cycle, "N-" + cycle);
        }
        assertThat(transactions.commits.get()).isEqualTo(10); // 주기당 커밋 1번 (따로 쓰는 키도 같은 커밋)
        assertThat(transactions.rollbacks.get()).isEqualTo(1); // 첫 주기의 본 묶음 실패만
        assertThat(flusher.stats().rowsDropped()).isEqualTo(10);
        assertThat(flusher.stats().flushFail()).isZero();
        assertThat(lines(Level.ERROR)).hasSize(1);
    }

    @Test
    void 떼어_낸_키의_값이_정상이_되면_저장되고_본_묶음으로_돌아간다() {
        sendAgvs("N-1", LONG_NODE, "N-1");
        flusher.flush();
        assertThat(flusher.stats().keysSeparate()).isEqualTo(1);

        clock.advance(Duration.ofSeconds(1));
        sendAgvs("N-2", "N-OK", "N-2");
        repository.agvCalls.clear();
        assertThat(flusher.flush()).isEqualTo(Result.OK);

        assertThat(repository.agvCalls.stream().map(Set::copyOf).toList())
                .containsExactly(Set.of("AGV-B01", "AGV-B03"), Set.of("AGV-B02")); // 이번에는 아직 따로
        assertThat(jdbc.queryForObject("SELECT last_node_id FROM agv_state WHERE agv_id = 'AGV-B02'", String.class))
                .isEqualTo("N-OK");
        assertThat(flusher.stats().keysSeparate()).isZero();

        clock.advance(Duration.ofSeconds(1));
        sendAgvs("N-3", "N-3", "N-3");
        repository.agvCalls.clear();
        flusher.flush();

        assertThat(repository.agvCalls.stream().map(Set::copyOf).toList())
                .containsExactly(Set.of("AGV-B01", "AGV-B02", "AGV-B03")); // 다시 본 묶음 하나
    }

    /** 이미 떼어 낸 키가 있는 주기에 본 묶음의 다른 키가 새로 실패해도, 떼어 낸 키의 행을 잃지 않는다 */
    @Test
    void 본_묶음을_행마다_다시_쓸_때_따로_쓰는_키의_행도_함께_쓴다() {
        sendAgvs("N-1", LONG_NODE, "N-1"); // B02 를 떼어 낸다
        flusher.flush();

        clock.advance(Duration.ofSeconds(1));
        sendAgvs("N-2", "N-OK", LONG_NODE); // B02 는 정상이 됐고, B03 이 새로 실패
        assertThat(flusher.flush()).isEqualTo(Result.OK);

        assertThat(jdbc.queryForList("SELECT agv_id || ':' || last_node_id FROM agv_state ORDER BY agv_id",
                String.class)).containsExactly("AGV-B01:N-2", "AGV-B02:N-OK", "AGV-B03:N-1");
        assertThat(flusher.stats().keysSeparate()).isEqualTo(1); // B02 는 돌아가고 B03 이 떼어졌다
        assertThat(flusher.stats().rowsDropped()).isEqualTo(2);
        assertThat(transactions.commits.get()).isEqualTo(2);
    }

    /** alarm_code 는 두 표 모두 varchar(20)(V2:85, :108). FAULT 에 21자면 설비 상태 행과 그 이력 행이 함께 실패한다 */
    @Test
    void 떼어_낸_설비_키는_그_설비의_이력도_본_묶음_밖에서_쓴다() {
        handleState(msg.equipStatus("S1-EQ1", "RUN"));
        handleState(msg.equipStatus("S2-EQ1", "FAULT").with("alarm_code", "E".repeat(21)));
        flusher.flush();
        assertThat(lines(Level.ERROR)).hasSize(2)
                .anySatisfy(l -> assertThat(l).contains("table=equipment_state").contains("key=S2-EQ1"))
                .anySatisfy(l -> assertThat(l).contains("table=equipment_event").contains("key=S2-EQ1"));

        clock.advance(Duration.ofSeconds(1));
        handleState(msg.equipStatus("S1-EQ1", "IDLE"));
        handleState(msg.equipStatus("S2-EQ1", "RUN")); // 정상 값: 상태 행과 이력(FAULT→RUN) 모두 쓸 수 있다
        repository.eventCalls.clear();
        assertThat(flusher.flush()).isEqualTo(Result.OK);

        assertThat(repository.eventCalls).containsExactly(List.of("S1-EQ1"), List.of("S2-EQ1")); // 본 묶음 + 따로
        assertThat(jdbc.queryForList("SELECT equip_id || ':' || to_state FROM equipment_event ORDER BY id",
                String.class)).containsExactly("S1-EQ1:RUN", "S1-EQ1:IDLE", "S2-EQ1:RUN");
        assertThat(flusher.stats().keysSeparate()).isZero(); // 모두 성공해 본 묶음으로 돌아갔다
    }

    @Test
    void 상태_행과_그_이력은_같은_커밋에_들어가고_실패하면_둘_다_없다() {
        handleState(msg.equipStatus("S2-EQ1", "RUN")); // 설비 상태 1행 + 이력 1행
        handleState(msg.agvState("AGV-B01", ++headerId));
        repository.failAgv = new TransientDataAccessResourceException("DB 잠시 끊김(가짜)"); // 마지막(AGV)에서 실패

        assertThat(flusher.flush()).isEqualTo(Result.FAILED);

        assertThat(count(jdbc, "equipment_state")).isZero(); // 앞에서 쓴 설비 행과 이력도 함께 롤백
        assertThat(count(jdbc, "equipment_event")).isZero();

        repository.failAgv = null;
        assertThat(flusher.flush()).isEqualTo(Result.OK); // 되돌린 것을 다시

        assertThat(count(jdbc, "equipment_state")).isEqualTo(1);
        assertThat(count(jdbc, "equipment_event")).isEqualTo(1);
        assertThat(count(jdbc, "agv_state")).isEqualTo(1);
    }

    // ---------- 도우미 ----------

    /** AGV-B01·B02·B03 에 lastNodeId 를 넣어 보낸다 */
    private void sendAgvs(String b01, String b02, String b03) {
        headerId++;
        handleState(msg.agvState("AGV-B01", headerId).with("lastNodeId", b01));
        handleState(msg.agvState("AGV-B02", headerId).with("lastNodeId", b02));
        handleState(msg.agvState("AGV-B03", headerId).with("lastNodeId", b03));
    }

    /** 같은 예외로 5주기 연속 실패시켜도 행마다 쓰지 않는다(AGV 호출이 늘 3행 묶음) */
    private void assertNeverIsolates(RuntimeException error) {
        repository.agvRule = ids -> error;
        for (int cycle = 1; cycle <= 5; cycle++) {
            clock.advance(Duration.ofSeconds(1));
            sendAgvs("N-" + cycle, "N-" + cycle, "N-" + cycle);
            assertThat(flusher.flush()).isEqualTo(Result.FAILED);
        }
        assertThat(repository.agvCalls).hasSize(5).allSatisfy(ids -> assertThat(ids).hasSize(3));
        assertThat(flusher.stats().keysSeparate()).isZero();
        assertThat(warnings("isolate")).isEmpty();
    }

    private List<String> errors(String table) {
        return lines(Level.ERROR).stream().filter(l -> l.contains("table=" + table)).toList();
    }

    private List<String> warnings(String marker) {
        return lines(Level.WARN).stream().filter(l -> l.contains(marker)).toList();
    }

    private void handleState(Msg m) {
        assertThat(service.handleState(m.topic(), m.json()).status()).isEqualTo(HandleResult.Status.ACCEPTED);
    }

    private List<String> lines(Level level) {
        return logs.list.stream().filter(e -> e.getLevel() == level).map(ILoggingEvent::getFormattedMessage).toList();
    }

    private AgvStatus agv(String lastNodeId) {
        return new AgvStatus("AGV-B01", 1.0, 2.0, 0.0, lastNodeId, false, 80.0, null, List.of(), List.of(),
                null, null, false, 1, clock.instant(), clock.instant());
    }

    /** 실제 저장소. AGV·이력 묶음 호출마다 키 목록을 적고, AGV 에 실패를 넣을 수 있다 */
    static final class RecordingRepository extends JdbcTrackingRepository {
        final List<List<String>> agvCalls = new CopyOnWriteArrayList<>();
        final List<List<String>> eventCalls = new CopyOnWriteArrayList<>();
        volatile RuntimeException failAgv;
        /** AGV 호출의 키 목록을 보고 던질 예외를 고른다. null 이면 정상 저장 */
        volatile Function<List<String>, RuntimeException> agvRule = ids -> null;

        RecordingRepository(JdbcTemplate jdbc) {
            super(jdbc);
        }

        @Override
        public void saveEquipmentEvents(List<EquipmentEvent> events) {
            eventCalls.add(events.stream().map(EquipmentEvent::equipId).toList());
            super.saveEquipmentEvents(events);
        }

        @Override
        public void saveAgvStates(List<AgvStatus> states) {
            List<String> ids = states.stream().map(AgvStatus::agvId).toList();
            agvCalls.add(ids);
            if (failAgv != null) {
                throw failAgv;
            }
            RuntimeException ruled = agvRule.apply(ids);
            if (ruled != null) {
                throw ruled;
            }
            super.saveAgvStates(states);
        }
    }

    /** 운영과 같은 트랜잭션 관리자. 실제 커밋·롤백 수를 센다(savepoint 해제·되돌리기는 세지 않는다) */
    static final class CountingTransactionManager extends JdbcTransactionManager {
        final AtomicInteger commits = new AtomicInteger();
        final AtomicInteger rollbacks = new AtomicInteger();

        CountingTransactionManager(DataSource dataSource) {
            super(dataSource);
        }

        @Override
        protected void doCommit(DefaultTransactionStatus status) {
            commits.incrementAndGet();
            super.doCommit(status);
        }

        @Override
        protected void doRollback(DefaultTransactionStatus status) {
            rollbacks.incrementAndGet();
            super.doRollback(status);
        }
    }
}
