package com.sfaas3.team3.tracking.service;

import com.sfaas3.team3.tracking.domain.AgvStatus;
import com.sfaas3.team3.tracking.domain.EquipmentEvent;
import com.sfaas3.team3.tracking.domain.EquipmentState;
import com.sfaas3.team3.tracking.domain.LineState;
import com.sfaas3.team3.tracking.repository.TrackingRepository;
import com.sfaas3.team3.tracking.service.IngestStats.FailType;
import com.sfaas3.team3.tracking.service.StateBatch.Marked;
import java.math.BigDecimal;
import java.sql.SQLException;
import java.sql.SQLNonTransientConnectionException;
import java.sql.SQLRecoverableException;
import java.sql.SQLTransientException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.TransactionTimedOutException;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * batch 모드의 상태 묶음 저장기 (#1 계획 PR2 2-c, D34·D35).
 *
 * <p>flush 한 번: 서비스에서 바뀐 것을 꺼낸다(서비스 잠금 안, 메모리만) → 잠금 밖에서 한 트랜잭션으로
 * 이력 → 설비 → 라인 → AGV 를 쓴다 → 커밋 1번. 바뀐 것이 없으면 DB 를 부르지 않는다.
 *
 * <p>실패 처리.
 * <ul>
 *   <li>묶음 전체 실패(일시 오류, 연결 오류 등): 꺼낸 것을 되돌린다(처음 표시 시각 그대로, 이력은 큐 앞). 다음 주기에 다시.
 *       WARN 은 연속 실패의 첫 번째와 그 뒤 warnEvery 번마다. 회복하면 INFO. (2-c-1)</li>
 *   <li>한 행 실패(DataIntegrityViolationException): 롤백 뒤 같은 주기 안에서 한 트랜잭션으로 행마다 savepoint 를 걸어
 *       다시 쓴다. 실패한 행만 버리고 나머지는 커밋한다. (2-c-2)</li>
 *   <li>따로 쓰는 키: 한 번 실패한 키는 다음 주기부터 본 묶음에서 빼서, 같은 트랜잭션 안에서 본 묶음 뒤에 savepoint 로 하나씩
 *       쓴다. 이번 주기에 그 키의 행이 모두 성공하면 본 묶음으로 돌린다. 그래서 한 키가 계속 실패해도 나머지는 매 주기
 *       묶음 한 번 + 커밋 한 번이다. 설비 키는 그 설비의 이력 행도 함께 따로 쓴다. (2-c-2)</li>
 *   <li>안전장치: 일시 오류·연결 오류가 아닌 묶음 전체 실패가 연속 isolateAfter 번이면, 행마다 savepoint 로 한 번 써서
 *       범인 행을 가려낸다. 행마다 쓰기도 통째로 실패하면 되돌리고 다음 주기에 다시 한다. (2-c-2)</li>
 *   <li>롤백·커밋 실패(TransactionSystemException): 진짜 원인은 getApplicationException() 에 따로 들어 있다. 그 사슬도
 *       같은 규칙으로 본다. 원인이 없으면 일시·연결 오류로 보지 않고 실패로 세며 WARN 을 남긴다. (#27)</li>
 *   <li>한 행 실패 ERROR(이력 행 포함)는 "표:키"마다 처음 1번과 그 뒤 warnEvery 번마다. 그 키가 본 묶음으로 돌아가면 다시 센다.</li>
 * </ul>
 *
 * <p>트랜잭션은 @Transactional 대신 TransactionTemplate 으로 건다(D34, AGENTS §5 의 예외). "묶음 시도 → 실패하면 행별 다시"를
 * 한 클래스 안에서 하는데, 같은 클래스 안 호출은 @Transactional 프록시를 거치지 않기 때문이다.
 *
 * <p>batch 모드일 때만 TrackingConfig 가 만들고, TrackingRunner 가 주기마다(flushScheduled)·종료 때(flushFinal) 부른다(2-d).
 */
public class StateFlusher {

    private static final Logger log = LoggerFactory.getLogger(StateFlusher.class);

    /** WARN 간격 기본값(D35): 주기 1초면 30초마다 1줄(계산) */
    public static final int DEFAULT_WARN_EVERY = 30;
    /**
     * 안전장치가 행마다 가려내기까지의 연속 실패 수 기본값. 3은 가정이다(잰 값 아님): 1~2번은 우연한 실패일 수 있고,
     * 주기 1초면 약 3초 안에 범인 행을 떼어 낸다(계산). 설정에는 아직 연결하지 않았다(앱은 이 기본값으로 돈다).
     */
    public static final int DEFAULT_ISOLATE_AFTER = 3;

    static final String EQUIPMENT_STATE = "equipment_state";
    static final String EQUIPMENT_EVENT = "equipment_event";
    static final String LINE_STATE = "line_state";
    static final String AGV_STATE = "agv_state";

    /** flush 한 번의 결과 */
    public enum Result {
        /** 바뀐 것이 없어 DB 를 부르지 않았다 */
        EMPTY,
        /** 커밋했다(한 행 실패로 버린 행이 있을 수 있다) */
        OK,
        /** 묶음 전체가 실패해 되돌렸다 */
        FAILED
    }

    private final TrackingService service;
    private final TrackingRepository repository;
    private final TransactionTemplate tx;        // 한 주기 = 한 트랜잭션
    private final TransactionTemplate savepoint; // 한 행 = 한 savepoint (같은 트랜잭션 안)
    private final Clock clock;
    private final int warnEvery;
    private final int isolateAfter;
    private final StateFlushStats stats = new StateFlushStats();

    // 따로 쓰는 키(사용자 지시 "나"). flush 잠금 안에서만 바꾸지만 stats() 가 다른 스레드에서 크기를 읽으므로 동시 Set
    private final Set<String> separateEquipments = ConcurrentHashMap.newKeySet(); // 설비 상태 + 그 설비의 이력
    private final Set<String> separateLines = ConcurrentHashMap.newKeySet();
    private final Set<String> separateAgvs = ConcurrentHashMap.newKeySet();
    // "표:키" → 본 묶음으로 돌아간 뒤 몇 번째 한 행 실패인지(ERROR 간격 용). 키는 장비 수만큼이라 커지지 않는다
    private final Map<String, Integer> rowFailCounts = new ConcurrentHashMap<>();

    // 아래는 flush 잠금(synchronized) 안에서만 쓴다
    private Instant failingSince;
    private long lastEventsDropped;
    private int dropStreak;
    private int suspectStreak; // 일시 오류·연결 오류가 아닌 묶음 전체 실패가 연속된 수(안전장치 용)
    private int txNoCauseCount; // 원인 없는 TransactionSystemException 으로 실패한 수(WARN 간격 용). 성공하면 0

    public StateFlusher(TrackingService service, TrackingRepository repository,
                        PlatformTransactionManager transactionManager, Clock clock, int warnEvery) {
        this(service, repository, transactionManager, clock, warnEvery, DEFAULT_ISOLATE_AFTER);
    }

    /**
     * @param warnEvery    연속 실패·이력 버림 WARN, 한 행 실패 ERROR 간격. 첫 번째와 그 뒤 이 수마다 1줄 (설정 연결은 2-d)
     * @param isolateAfter 일시 오류가 아닌 묶음 전체 실패가 이 수만큼 연속이면 행마다 써서 범인 행을 가려낸다 (설정 연결 없음)
     */
    public StateFlusher(TrackingService service, TrackingRepository repository,
                        PlatformTransactionManager transactionManager, Clock clock, int warnEvery, int isolateAfter) {
        if (warnEvery < 1) {
            throw new IllegalArgumentException("WARN 간격은 1 이상이어야 한다: " + warnEvery);
        }
        if (isolateAfter < 1) {
            throw new IllegalArgumentException("가려내기까지의 연속 실패 수는 1 이상이어야 한다: " + isolateAfter);
        }
        this.service = service;
        this.repository = repository;
        this.tx = new TransactionTemplate(transactionManager); // 기본 REQUIRED: 저장 스레드에는 바깥 트랜잭션이 없어 새로 연다
        this.savepoint = new TransactionTemplate(transactionManager);
        this.savepoint.setPropagationBehavior(TransactionDefinition.PROPAGATION_NESTED); // 바깥 트랜잭션 안의 savepoint
        this.clock = clock;
        this.warnEvery = warnEvery;
        this.isolateAfter = isolateAfter;
        this.lastEventsDropped = service.stateEventsDropped();
    }

    /**
     * 한 주기 저장. synchronized: 주기 저장과 종료 저장이 겹치지 않게 한다.
     * 서비스 잠금은 꺼낼 때(drainStateChanges)와 되돌릴 때만 잡고, DB 를 쓰는 동안에는 잡지 않는다.
     */
    public synchronized Result flush() {
        try {
            return flushOnce();
        } finally {
            warnIfEventsDropped(); // 실패해 되돌릴 때도 버릴 수 있으므로 결과와 관계없이 본다
        }
    }

    /** 저장 스레드가 주기마다 부른다(2-d). 예외를 밖으로 내지 않는다: 내면 ScheduledExecutorService 가 다음 주기를 취소한다 */
    public void flushScheduled() {
        try {
            flush();
        } catch (RuntimeException e) {
            log.error("상태 묶음 저장 중 예상하지 못한 오류. 다음 주기에 다시 한다", e);
        }
    }

    /**
     * 종료 때 마지막 저장 1번(D38). 실패하면 ERROR 에 남은 수를 남긴다.
     *
     * @return 남은 것 없이 끝났으면 true
     */
    public boolean flushFinal() {
        if (flush() == Result.FAILED) {
            log.error("종료 저장 실패: 저장하지 못한 상태를 남긴 채 끝낸다 pending_keys={} pending_events={}",
                    service.pendingStateKeys(), service.pendingStateEvents());
            return false;
        }
        return true;
    }

    public StateFlushStats.Snapshot stats() {
        int separate = separateEquipments.size() + separateLines.size() + separateAgvs.size();
        return stats.snapshot(service.stateEventsDropped(), separate, service.pendingStateKeys(),
                service.pendingStateEvents());
    }

    private Result flushOnce() {
        long started = System.nanoTime();
        StateBatch drained = service.drainStateChanges(); // 서비스 잠금 안: 메모리만 읽어 짧다
        if (drained.isEmpty()) {
            return Result.EMPTY; // DB·트랜잭션을 부르지 않는다
        }
        Written written;
        try {
            written = write(drained); // 서비스 잠금 밖
        } catch (RuntimeException e) {
            RuntimeException failure = e;
            written = null;
            if (isolateDue(e)) {
                try {
                    written = writeIsolated(drained); // 안전장치: 행마다 savepoint 로 한 번 써서 범인 행을 가려낸다
                } catch (RuntimeException again) {
                    failure = again; // 행마다 쓰기도 통째로 실패: 아래에서 되돌린다
                }
            }
            if (written == null) {
                service.requeueStateChanges(drained); // 처음 표시 시각 그대로, 이력은 큐 앞으로. 값은 다음에 메모리에서 다시 읽는다
                failed(failure, System.nanoTime() - started);
                return Result.FAILED;
            }
        }
        succeeded(drained, written, System.nanoTime() - started);
        return Result.OK;
    }

    /** 한 트랜잭션으로 쓴다. 본 묶음에서 한 행이 실패하면 롤백된 뒤 행마다 savepoint 로 한 번 더 쓴다(같은 주기) */
    private Written write(StateBatch drained) {
        StateBatch main = part(drained, false);
        StateBatch separate = part(drained, true);
        try {
            return tx.execute(status -> {
                writeBatch(main);                         // 본 묶음: 표마다 batchUpdate 1번
                Written written = Written.of(main);
                written.add(writeOneByOne(separate));     // 따로 쓰는 키: 본 묶음 뒤, 같은 트랜잭션에서 savepoint 로 하나씩
                return written;                           // 여기서 정상 반환하면 TransactionTemplate 이 커밋 1번
            });
        } catch (DataIntegrityViolationException rowFailed) {
            // 본 묶음 안 한 행 실패. PostgreSQL 은 한 문장이 실패하면 트랜잭션 전체가 중단되므로 이미 롤백됐다(2-a 결과).
            // 어느 행인지는 드라이버 메시지(언어마다 다름) 대신 행마다 savepoint 로 다시 써서 찾는다
            return tx.execute(status -> writeOneByOne(drained));
        }
    }

    /**
     * 안전장치를 탈 차례인지. 일시 오류·연결 오류면 연속을 끊는다. 아니면 세고, isolateAfter 번째면 true 와 함께 0으로 되돌린다
     * (가려내기가 실패해도 다음 가려내기는 다시 isolateAfter 번 뒤).
     */
    private boolean isolateDue(RuntimeException e) {
        if (isTransientOrConnection(e)) {
            suspectStreak = 0;
            return false;
        }
        suspectStreak++;
        warnIfTransactionFailedWithoutCause(e);
        if (suspectStreak < isolateAfter) {
            return false;
        }
        log.warn("안전장치: 일시 오류가 아닌 묶음 전체 실패가 연속 {}번이라 행마다 나눠 써서 범인 행을 가려낸다 "
                + "isolate_after={} cause={}", suspectStreak, isolateAfter, e.toString());
        suspectStreak = 0;
        return true;
    }

    /**
     * 원인(applicationException)이 없는 TransactionSystemException 이면 WARN. 처음 1번과 그 뒤 warnEvery 번마다.
     * 일시·연결 오류가 아니라고 판정한 뒤에만 부른다(커밋 실패처럼 getCause() 에 연결 오류가 있으면 여기 오지 않는다).
     */
    private void warnIfTransactionFailedWithoutCause(RuntimeException e) {
        if (!hasTransactionFailureWithoutCause(e)) {
            return;
        }
        txNoCauseCount++;
        if (isWarnTurn(txNoCauseCount)) {
            log.warn("원인을 알 수 없는 트랜잭션 실패(TransactionSystemException 에 applicationException 없음): "
                            + "일시·연결 오류로 보지 않고 실패로 센다 tx_no_cause_count={} suspect_streak={} sql_state={} cause={}",
                    txNoCauseCount, suspectStreak, sqlState(e), e.toString());
        }
    }

    private Written writeIsolated(StateBatch drained) {
        return tx.execute(status -> writeOneByOne(drained)); // 한 트랜잭션, 행마다 savepoint. 커밋 1번
    }

    /** 본 묶음(따로 쓰는 키가 아닌 것) 또는 따로 쓰는 키만. 설비 키는 그 설비의 이력도 같은 쪽으로 보낸다 */
    private StateBatch part(StateBatch batch, boolean separate) {
        return new StateBatch(
                batch.equipments().stream().filter(m -> separateEquipments.contains(m.value().equipId()) == separate)
                        .toList(),
                batch.lines().stream().filter(m -> separateLines.contains(m.value().zoneId()) == separate).toList(),
                batch.agvs().stream().filter(m -> separateAgvs.contains(m.value().agvId()) == separate).toList(),
                batch.events().stream().filter(e -> separateEquipments.contains(e.equipId()) == separate).toList());
    }

    /** 순서: 이력 → 설비 → 라인 → AGV. 빈 표는 부르지 않는다 */
    private void writeBatch(StateBatch batch) {
        if (!batch.events().isEmpty()) {
            repository.saveEquipmentEvents(batch.events());
        }
        if (!batch.equipments().isEmpty()) {
            repository.saveEquipmentStates(batch.equipments().stream().map(Marked::value).toList());
        }
        if (!batch.lines().isEmpty()) {
            repository.saveLineStates(batch.lines().stream().map(Marked::value).toList());
        }
        if (!batch.agvs().isEmpty()) {
            repository.saveAgvStates(batch.agvs().stream().map(Marked::value).toList());
        }
    }

    /** 바깥 트랜잭션 안에서 부른다. 행마다 savepoint: 실패한 행만 되돌리고 계속한다 */
    private Written writeOneByOne(StateBatch batch) {
        Written written = new Written();
        for (EquipmentEvent event : batch.events()) {
            if (tryRow(written, EQUIPMENT_EVENT, event.equipId(), () -> repository.saveEquipmentEvents(List.of(event)))) {
                written.events++;
            }
        }
        for (Marked<EquipmentState> m : batch.equipments()) {
            if (tryRow(written, EQUIPMENT_STATE, m.value().equipId(),
                    () -> repository.saveEquipmentStates(List.of(m.value())))) {
                written.equipment(m.markedAt());
            }
        }
        for (Marked<LineState> m : batch.lines()) {
            if (tryRow(written, LINE_STATE, m.value().zoneId(), () -> repository.saveLineStates(List.of(m.value())))) {
                written.line(m.markedAt());
            }
        }
        for (Marked<AgvStatus> m : batch.agvs()) {
            if (tryRow(written, AGV_STATE, m.value().agvId(), () -> repository.saveAgvStates(List.of(m.value())))) {
                written.agv(m.markedAt());
            }
        }
        return written;
    }

    /**
     * 한 행을 savepoint 안에서 쓴다.
     * 일시 오류·연결 오류는 그 행 탓이 아니므로 밖으로 던져 트랜잭션 전체를 실패시킨다(되돌리고 다음 주기에).
     * 그 밖의 예외(DataIntegrityViolation, 안전장치가 찾는 값 변환 오류 등)는 그 행의 실패로 보고 savepoint 까지만 되돌린다.
     *
     * @return 썼으면 true
     */
    private boolean tryRow(Written written, String table, String key, Runnable write) {
        try {
            savepoint.executeWithoutResult(status -> write.run()); // NESTED: 시작에 SAVEPOINT, 실패하면 ROLLBACK TO SAVEPOINT
            return true;
        } catch (RuntimeException e) {
            if (isTransientOrConnection(e)) {
                throw e;
            }
            written.failures.add(new RowFailure(table, key, e)); // 바깥 트랜잭션은 계속 쓸 수 있다
            return false;
        }
    }

    private void succeeded(StateBatch drained, Written written, long nanos) {
        Instant committedAt = clock.instant();
        suspectStreak = 0;
        txNoCauseCount = 0;
        int previousStreak = stats.succeeded(nanos, written.equipments, written.lines, written.agvs, written.events,
                written.failures.size());
        // save_lat: 커밋에 성공한 상태 행마다 (커밋 시각 − 처음 표시 시각). 실패 뒤 다시 쓴 행은 기다린 시간이 들어간다
        written.markedAts.forEach(markedAt -> stats.recordSaveLatency(Duration.between(markedAt, committedAt)));
        updateSeparateKeys(drained, written.failures); // 돌아간 키의 실패 수를 지운 뒤에
        written.failures.forEach(this::logRowFailure);  // 이번 실패를 센다
        if (previousStreak > 0) {
            log.info("상태 묶음 저장 회복 streak={} failed_for={}", previousStreak,
                    seconds(Duration.between(failingSince, committedAt)));
            failingSince = null;
        }
    }

    private void failed(RuntimeException e, long nanos) {
        FailType type = IngestStats.classify(e);
        int streak = stats.failed(type, nanos);
        if (streak == 1) {
            failingSince = clock.instant();
        }
        if (isWarnTurn(streak)) {
            log.warn("상태 묶음 저장 실패: 꺼낸 것을 되돌리고 다음 주기에 다시 한다 streak={} type={} pending_keys={} "
                            + "pending_events={} cause={}", streak, type, service.pendingStateKeys(),
                    service.pendingStateEvents(), e.toString());
        }
    }

    /** 이번 주기에 행이 있었던 키: 실패했으면 따로 쓰는 키로, 모두 성공했으면 본 묶음으로(그 키의 실패 수도 지운다) */
    private void updateSeparateKeys(StateBatch drained, List<RowFailure> failures) {
        drained.equipments().forEach(m -> place(separateEquipments, m.value().equipId(), failures,
                EQUIPMENT_STATE, EQUIPMENT_EVENT));
        drained.events().forEach(e -> place(separateEquipments, e.equipId(), failures, EQUIPMENT_STATE, EQUIPMENT_EVENT));
        drained.lines().forEach(m -> place(separateLines, m.value().zoneId(), failures, LINE_STATE));
        drained.agvs().forEach(m -> place(separateAgvs, m.value().agvId(), failures, AGV_STATE));
    }

    private void place(Set<String> separate, String key, List<RowFailure> failures, String... tables) {
        List<String> tableList = List.of(tables);
        boolean failed = failures.stream().anyMatch(f -> f.key().equals(key) && tableList.contains(f.table()));
        if (failed) {
            separate.add(key);
        } else {
            separate.remove(key);
            tableList.forEach(table -> rowFailCounts.remove(table + ":" + key)); // 돌아갔으니 다시 센다
        }
    }

    /** ERROR 는 "표:키"마다 처음 1번과 그 뒤 warnEvery 번마다. 남기지 않은 실패도 flush_rows_dropped 로는 센다 */
    private void logRowFailure(RowFailure f) {
        int count = rowFailCounts.merge(f.table() + ":" + f.key(), 1, Integer::sum);
        if (isWarnTurn(count)) {
            log.error("상태 저장 한 행 실패: 그 행만 버리고 나머지는 커밋했다. 이 키는 다음 주기부터 따로 쓴다 "
                            + "table={} key={} count={} sql_state={} cause={}", f.table(), f.key(), count,
                    sqlState(f.error()), causeMessage(f.error()));
        }
    }

    /** 이력 큐 상한을 넘어 버린 수가 늘었으면 WARN. 간격은 저장 실패와 같다(연속으로 버린 flush 의 첫 번째와 그 뒤 warnEvery 번마다) */
    private void warnIfEventsDropped() {
        long dropped = service.stateEventsDropped();
        if (dropped > lastEventsDropped) {
            dropStreak++;
            if (isWarnTurn(dropStreak)) {
                log.warn("상태 변화 이력 큐가 상한을 넘어 오래된 이력을 버렸다 events_dropped={} inc={} streak={}",
                        dropped, dropped - lastEventsDropped, dropStreak);
            }
        } else {
            dropStreak = 0;
        }
        lastEventsDropped = dropped;
    }

    private boolean isWarnTurn(int streak) {
        return streak == 1 || (streak - 1) % warnEvery == 0; // 1, 1+warnEvery, 1+2·warnEvery, ...
    }

    /**
     * 그 행 탓이 아닌 실패인지: 일시 오류(시간 초과·잠금 등), 연결 실패. 예외 사슬 전체를 본다.
     * DataAccessResourceFailureException(연결 실패)은 IngestStats.classify 로는 NONTRANSIENT 지만 여기서는 연결 오류로 본다.
     * SQLState 08xxx = 연결 오류, 57014 = 문장 시간 초과, 57P0x = 서버 종료 중(PostgreSQL).
     *
     * <p>TransactionSystemException(롤백·커밋 실패)이면 getApplicationException() 사슬도 같은 규칙으로 본다(#27).
     * 쓰는 도중 DB 가 꺼지면 "쓰기 실패(연결 오류) → 롤백도 실패"가 되는데, 이때 getCause() 는 롤백이 실패한 이유
     * (닫힌 커넥션, SQLState 없음)이고, 처음의 쓰기 실패는 getApplicationException() 에만 있다(측정 2026-12-11).
     * 판정은 예외 종류와 SQLState 로만 한다. 메시지 문자열은 보지 않는다(드라이버 언어마다 다르다).
     */
    static boolean isTransientOrConnection(Throwable e) {
        return isTransientOrConnection(e, Collections.newSetFromMap(new IdentityHashMap<>()));
    }

    /** seen: 이미 본 예외. 사슬이 자기 자신이나 서로를 가리켜도 끝나게 한다 */
    private static boolean isTransientOrConnection(Throwable e, Set<Throwable> seen) {
        for (Throwable t = e; t != null && seen.add(t); t = t.getCause()) {
            if (t instanceof TransientDataAccessException || t instanceof DataAccessResourceFailureException
                    || t instanceof CannotCreateTransactionException || t instanceof TransactionTimedOutException
                    || t instanceof SQLTransientException || t instanceof SQLRecoverableException
                    || t instanceof SQLNonTransientConnectionException) {
                return true;
            }
            if (t instanceof SQLException sql && sql.getSQLState() != null) {
                String state = sql.getSQLState();
                if (state.startsWith("08") || state.equals("57014") || state.startsWith("57P")) {
                    return true;
                }
            }
            // 롤백·커밋 실패: 트랜잭션 안에서 먼저 난 예외는 getCause() 가 아니라 여기에 들어 있다
            if (t instanceof TransactionSystemException tx && tx.getApplicationException() != null
                    && isTransientOrConnection(tx.getApplicationException(), seen)) {
                return true;
            }
        }
        return false;
    }

    /** 사슬 안에 applicationException 이 없는 TransactionSystemException 이 있는지 */
    private static boolean hasTransactionFailureWithoutCause(Throwable e) {
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable t = e; t != null && seen.add(t); t = t.getCause()) {
            if (t instanceof TransactionSystemException tx && tx.getApplicationException() == null) {
                return true;
            }
        }
        return false;
    }

    /** SQLState 는 바깥 Spring 예외에 없고 안쪽 SQLException 에 있다(2-a 결과). 없으면 "-" */
    static String sqlState(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (t instanceof SQLException sql && sql.getSQLState() != null) {
                return sql.getSQLState();
            }
        }
        return "-";
    }

    private static String causeMessage(RuntimeException e) {
        return e instanceof DataAccessException d ? d.getMostSpecificCause().getMessage() : e.toString();
    }

    private static String seconds(Duration d) {
        return BigDecimal.valueOf(d.toMillis(), 3).stripTrailingZeros().toPlainString() + "s";
    }

    private record RowFailure(String table, String key, RuntimeException error) {
    }

    /** 한 트랜잭션에서 쓴 것. flush 잠금 안의 지역 값이라 동시 자료구조가 필요 없다 */
    private static final class Written {
        int equipments;
        int lines;
        int agvs;
        int events;
        final List<Instant> markedAts = new ArrayList<>();
        final List<RowFailure> failures = new ArrayList<>();

        /** 묶음 전체를 썼을 때 */
        static Written of(StateBatch batch) {
            Written w = new Written();
            batch.equipments().forEach(m -> w.equipment(m.markedAt()));
            batch.lines().forEach(m -> w.line(m.markedAt()));
            batch.agvs().forEach(m -> w.agv(m.markedAt()));
            w.events = batch.events().size();
            return w;
        }

        void equipment(Instant markedAt) {
            equipments++;
            markedAts.add(markedAt);
        }

        void line(Instant markedAt) {
            lines++;
            markedAts.add(markedAt);
        }

        void agv(Instant markedAt) {
            agvs++;
            markedAts.add(markedAt);
        }

        void add(Written other) {
            equipments += other.equipments;
            lines += other.lines;
            agvs += other.agvs;
            events += other.events;
            markedAts.addAll(other.markedAts);
            failures.addAll(other.failures);
        }
    }
}
