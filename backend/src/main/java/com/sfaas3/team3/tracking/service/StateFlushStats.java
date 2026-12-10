package com.sfaas3.team3.tracking.service;

import com.sfaas3.team3.tracking.service.IngestStats.FailType;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAccumulator;
import java.util.concurrent.atomic.LongAdder;

/**
 * 상태 묶음 저장(StateFlusher)의 수 (#1 계획 PR2 2-c, D37). 요약 로그 줄에 키를 더하는 것은 2-d 이고, 여기서는 모으기만 한다.
 *
 * <p>누적 값은 비우지 않는다(D19). 연속 실패 수만 지금 값이다. 밀린 수·따로 쓰는 키 수·버린 이력 수는 이 클래스가 들고 있지
 * 않고, 스냅숏을 만들 때 부르는 쪽(StateFlusher)이 지금 값을 넘긴다.
 *
 * <p>save_lat = 커밋한 시각 − 처음 바뀜 표시 시각. 커밋에 성공한 상태 행마다 1개. 칸 경계는 D24(LatencyHistogram 재사용).
 */
public final class StateFlushStats {

    private final LongAdder ok = new LongAdder();
    private final LongAdder fail = new LongAdder();
    private final LongAdder[] failTypes = new LongAdder[FailType.values().length];
    private final AtomicInteger failStreak = new AtomicInteger();
    private final LongAdder rowsEquip = new LongAdder();
    private final LongAdder rowsLine = new LongAdder();
    private final LongAdder rowsAgv = new LongAdder();
    private final LongAdder rowsEvent = new LongAdder();
    private final LongAdder rowsDropped = new LongAdder();
    private final LongAdder nanosSum = new LongAdder();
    private final LongAccumulator nanosMax = new LongAccumulator(Math::max, 0);
    private final LatencyHistogram saveLatency = new LatencyHistogram();

    public StateFlushStats() {
        for (int i = 0; i < failTypes.length; i++) {
            failTypes[i] = new LongAdder();
        }
    }

    /**
     * 커밋 성공 1번. 연속 실패 수를 0으로 되돌리고, 되돌리기 전 값을 준다(회복 INFO 용).
     *
     * @param dropped 한 행 실패로 버린 행 수(상태 + 이력)
     */
    int succeeded(long nanos, int equip, int line, int agv, int event, int dropped) {
        ok.increment();
        rowsEquip.add(equip);
        rowsLine.add(line);
        rowsAgv.add(agv);
        rowsEvent.add(event);
        rowsDropped.add(dropped);
        took(nanos);
        return failStreak.getAndSet(0);
    }

    /** 묶음 전체 실패 1번. 몇 번째 연속 실패인지 준다(WARN 간격 용) */
    int failed(FailType type, long nanos) {
        fail.increment();
        failTypes[type.ordinal()].increment();
        took(nanos);
        return failStreak.incrementAndGet();
    }

    void recordSaveLatency(Duration latency) {
        saveLatency.record(latency);
    }

    private void took(long nanos) {
        nanosSum.add(nanos);
        nanosMax.accumulate(nanos);
    }

    /**
     * @param eventsDropped 이력 큐 상한을 넘어 버린 이력 수(누적, 버퍼가 센다)
     * @param keysSeparate  따로 쓰는 키 수(지금 값)
     * @param pendingKeys   아직 저장하지 않은 바뀜 표시 수(지금 값)
     * @param pendingEvents 아직 저장하지 않은 이력 수(지금 값)
     */
    Snapshot snapshot(long eventsDropped, int keysSeparate, int pendingKeys, int pendingEvents) {
        long okCount = ok.sum();
        long failCount = fail.sum();
        return new Snapshot(okCount + failCount, okCount, failCount,
                failTypes[FailType.TRANSIENT.ordinal()].sum(),
                failTypes[FailType.NONTRANSIENT.ordinal()].sum(),
                failTypes[FailType.OTHER.ordinal()].sum(),
                failStreak.get(),
                rowsEquip.sum(), rowsLine.sum(), rowsAgv.sum(), rowsEvent.sum(), rowsDropped.sum(),
                eventsDropped, keysSeparate, pendingKeys, pendingEvents,
                Duration.ofNanos(nanosSum.sum()).toMillis(), Duration.ofNanos(nanosMax.get()).toMillis(),
                saveLatency.snapshot());
    }

    /**
     * 한 시점의 값. 이름은 요약 로그 키(계획 PR2 "관측")와 맞춘다.
     *
     * @param flushN 저장을 시도한 수(= ok + fail). 바뀐 것이 없어 DB를 부르지 않은 flush 는 세지 않는다
     */
    public record Snapshot(long flushN, long flushOk, long flushFail, long failTransient, long failNontransient,
                           long failOther, int failStreak, long rowsEquip, long rowsLine, long rowsAgv,
                           long rowsEvent, long rowsDropped, long eventsDropped, int keysSeparate,
                           int pendingKeys, int pendingEvents, long msSum, long msMax,
                           LatencyHistogram.Snapshot saveLatency) {
    }
}
