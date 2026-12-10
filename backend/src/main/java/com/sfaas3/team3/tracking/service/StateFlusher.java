package com.sfaas3.team3.tracking.service;

import com.sfaas3.team3.tracking.repository.TrackingRepository;
import com.sfaas3.team3.tracking.service.IngestStats.FailType;
import com.sfaas3.team3.tracking.service.StateBatch.Marked;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * batch 모드의 상태 묶음 저장기 (#1 계획 PR2 2-c-1, D34·D35).
 *
 * <p>flush 한 번: 서비스에서 바뀐 것을 꺼낸다(서비스 잠금 안, 메모리만) → 잠금 밖에서 한 트랜잭션으로
 * 이력 → 설비 → 라인 → AGV 를 쓴다 → 커밋 1번. 바뀐 것이 없으면 DB 를 부르지 않는다.
 *
 * <p>묶음 전체 실패: 꺼낸 것을 되돌린다(처음 표시 시각 그대로, 이력은 큐 앞). 다음 주기에 다시 한다. 횟수 제한 없음.
 * WARN 은 연속 실패의 첫 번째와 그 뒤 warnEvery 번마다. 회복하면 INFO 에 연속 실패 수와 걸린 시간.
 *
 * <p>2-c-1 의 한계: 한 행 실패(DataIntegrityViolationException)도 묶음 전체 실패로 다룬다. 그래서 늘 실패하는 행이 하나
 * 있으면 묶음 전체가 매 주기 실패한다. 행별 savepoint 와 따로 쓰는 키는 2-c-2 에서 넣는다. 지금은 테스트만 부르므로
 * 앱 동작에는 영향이 없다(Runner·설정 연결은 2-d).
 *
 * <p>트랜잭션은 @Transactional 대신 TransactionTemplate 으로 건다(D34, AGENTS §5 의 예외). 2-c-2 의 "묶음 시도 → 실패하면
 * 행별 다시"를 한 클래스 안에서 하는데, 같은 클래스 안 호출은 @Transactional 프록시를 거치지 않기 때문이다.
 */
public class StateFlusher {

    private static final Logger log = LoggerFactory.getLogger(StateFlusher.class);

    /** WARN 간격 기본값(D35): 주기 1초면 30초마다 1줄(계산) */
    public static final int DEFAULT_WARN_EVERY = 30;

    /** flush 한 번의 결과 */
    public enum Result {
        /** 바뀐 것이 없어 DB 를 부르지 않았다 */
        EMPTY,
        /** 커밋했다 */
        OK,
        /** 묶음 전체가 실패해 되돌렸다 */
        FAILED
    }

    private final TrackingService service;
    private final TrackingRepository repository;
    private final TransactionTemplate tx; // 한 주기 = 한 트랜잭션
    private final Clock clock;
    private final int warnEvery;
    private final StateFlushStats stats = new StateFlushStats();

    // 아래 셋은 flush 잠금(synchronized) 안에서만 쓴다
    private Instant failingSince;
    private long lastEventsDropped;
    private int dropStreak;

    /**
     * @param warnEvery 연속 실패·이력 버림 WARN 간격. 첫 번째와 그 뒤 이 수마다 1줄 (설정 연결은 2-d)
     */
    public StateFlusher(TrackingService service, TrackingRepository repository,
                        PlatformTransactionManager transactionManager, Clock clock, int warnEvery) {
        if (warnEvery < 1) {
            throw new IllegalArgumentException("WARN 간격은 1 이상이어야 한다: " + warnEvery);
        }
        this.service = service;
        this.repository = repository;
        this.tx = new TransactionTemplate(transactionManager); // 기본 REQUIRED: 저장 스레드에는 바깥 트랜잭션이 없어 새로 연다
        this.clock = clock;
        this.warnEvery = warnEvery;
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
        return stats.snapshot(service.stateEventsDropped(), service.pendingStateKeys(), service.pendingStateEvents());
    }

    private Result flushOnce() {
        long started = System.nanoTime();
        StateBatch drained = service.drainStateChanges(); // 서비스 잠금 안: 메모리만 읽어 짧다
        if (drained.isEmpty()) {
            return Result.EMPTY; // DB·트랜잭션을 부르지 않는다
        }
        try {
            tx.executeWithoutResult(status -> writeBatch(drained)); // 서비스 잠금 밖. 예외 없이 끝나면 커밋 1번, 예외면 롤백
        } catch (RuntimeException e) {
            service.requeueStateChanges(drained); // 처음 표시 시각 그대로, 이력은 큐 앞으로. 값은 다음에 메모리에서 다시 읽는다
            failed(e, System.nanoTime() - started);
            return Result.FAILED;
        }
        succeeded(drained, System.nanoTime() - started);
        return Result.OK;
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

    private void succeeded(StateBatch batch, long nanos) {
        Instant committedAt = clock.instant();
        int previousStreak = stats.succeeded(nanos, batch.equipments().size(), batch.lines().size(),
                batch.agvs().size(), batch.events().size());
        // save_lat: 커밋에 성공한 상태 행마다 (커밋 시각 − 처음 표시 시각). 실패 뒤 다시 쓴 행은 기다린 시간이 들어간다
        batch.equipments().forEach(m -> stats.recordSaveLatency(Duration.between(m.markedAt(), committedAt)));
        batch.lines().forEach(m -> stats.recordSaveLatency(Duration.between(m.markedAt(), committedAt)));
        batch.agvs().forEach(m -> stats.recordSaveLatency(Duration.between(m.markedAt(), committedAt)));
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

    private static String seconds(Duration d) {
        return BigDecimal.valueOf(d.toMillis(), 3).stripTrailingZeros().toPlainString() + "s";
    }
}
