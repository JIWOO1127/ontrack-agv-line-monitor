package com.sfaas3.team3.tracking.service;

import com.sfaas3.team3.tracking.dto.RejectReason;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Supplier;
import java.util.function.ToLongFunction;
import org.springframework.dao.NonTransientDataAccessException;
import org.springframework.dao.TransientDataAccessException;

/**
 * 받은 메시지의 처리 결과 개수 (#5 PR4-a). 요약 로그 한 줄로 내보낸다(형식: docs/measure/ingest-stats-log.md).
 *
 * <p>개수는 앱 시작 뒤 누적이고 비우지 않는다(D19). 주기 값은 읽는 쪽이 앞 스냅숏과의 차이로 구한다.
 * 메시지마다 하는 일은 LongAdder 증가뿐이다(잠금 없음). 싱글톤에서 여러 스레드가 같이 써도 된다.
 * 거부 이유별 개수는 새로 세지 않고 TrackingService 가 이미 세는 값을 읽는다.
 * 상태 지연 히스토그램(#6 PR4-b)도 TrackingService 가 기록한 것을 읽어 줄 끝에 붙인다.
 * 브로커가 버린 수(#7 PR4-c)는 BrokerDropWatcher 가 받은 값을 읽어 그 뒤에 붙인다.
 * 상태 저장 방식과 묶음 저장 수(#29, D37)는 StateFlusher 가 모은 값을 읽어 맨 끝에 붙인다.
 */
public final class IngestStats {

    /** STATE: 바뀔 때 + 1초마다 다시 오는 현재값 토픽(TrackingRunner.SNAPSHOT_TOPICS). EVENT: 그 밖(한 번만 오는 사건) */
    public enum Kind { STATE, EVENT }

    /** 처리 결과. OK 는 handle 이 정상 반환한 뒤 = 프록시 커밋까지 끝난 뒤 */
    enum Outcome { RECV, OK, DUP, STALE, REJ, FAIL }

    /** Spring 예외 분류 그대로. NONTRANSIENT 는 "다시 해도 소용없다"는 뜻이 아니다(DB 연결 실패도 여기) */
    public enum FailType { TRANSIENT, NONTRANSIENT, OTHER }

    private final LongAdder[][] counts = new LongAdder[Kind.values().length][Outcome.values().length];
    private final LongAdder[] failTypes = new LongAdder[FailType.values().length];
    private final ToLongFunction<RejectReason> rejectedByReason;
    private final LatencyHistogram stateLatency;
    private final BrokerDropWatcher brokerDrops;
    /** null 이면 줄 끝에 state_write_mode·flush_*·save_lat_* 를 붙이지 않는다(저장 방식을 모르는 옛 생성자, 테스트용) */
    private final StateWriteMode stateWriteMode;
    private final Supplier<StateFlushStats.Snapshot> flushStats;
    /** 앞 요약 줄의 지연 스냅숏. 주기 백분위 = 지금 − 이것. summaryLine(synchronized) 안에서만 읽고 바꾼다 */
    private LatencyHistogram.Snapshot lastLatency;

    /** 브로커 감시 없이(요약 줄 broker_dropped=-). 테스트와 감시를 쓰지 않는 곳용 */
    public IngestStats(ToLongFunction<RejectReason> rejectedByReason, LatencyHistogram stateLatency) {
        this(rejectedByReason, stateLatency, BrokerDropWatcher.disabled());
    }

    /**
     * @param rejectedByReason 거부 이유별 누적 개수(TrackingService::rejectedCount)
     * @param stateLatency     상태 지연 히스토그램(TrackingService::stateLatency, #6)
     * @param brokerDrops      브로커 dropped 감시(#7). 요약 줄 맨 끝에 붙인다
     */
    public IngestStats(ToLongFunction<RejectReason> rejectedByReason, LatencyHistogram stateLatency,
                       BrokerDropWatcher brokerDrops) {
        this(rejectedByReason, stateLatency, brokerDrops, null, null);
    }

    /**
     * 앱(TrackingConfig)이 쓰는 생성자 (#29, D37). 줄 끝에 state_write_mode, flush_*, save_lat_* 를 붙인다.
     *
     * @param stateWriteMode 상태 저장 방식
     * @param flushStats     묶음 저장 수(StateFlusher::stats). immediate 면 저장기가 없으므로 null → 값은 모두 0
     */
    public IngestStats(ToLongFunction<RejectReason> rejectedByReason, LatencyHistogram stateLatency,
                       BrokerDropWatcher brokerDrops, StateWriteMode stateWriteMode,
                       Supplier<StateFlushStats.Snapshot> flushStats) {
        this.rejectedByReason = rejectedByReason;
        this.stateLatency = stateLatency;
        this.brokerDrops = brokerDrops;
        this.stateWriteMode = stateWriteMode;
        this.flushStats = flushStats != null ? flushStats : IngestStats::noFlush;
        this.lastLatency = new LatencyHistogram().snapshot(); // 첫 줄의 주기 = 앱 시작부터
        for (LongAdder[] row : counts) {
            for (int i = 0; i < row.length; i++) {
                row[i] = new LongAdder();
            }
        }
        for (int i = 0; i < failTypes.length; i++) {
            failTypes[i] = new LongAdder();
        }
    }

    /** 저장기가 없을 때(immediate)의 값: 모두 0, 표본 없음 */
    private static StateFlushStats.Snapshot noFlush() {
        return new StateFlushStats().snapshot(0, 0, 0, 0);
    }

    public static Kind kindOf(String topic) {
        return topic.endsWith("/status") || topic.endsWith("/data") || topic.endsWith("/state")
                ? Kind.STATE : Kind.EVENT;
    }

    /** 맨 바깥 예외만 본다. JdbcTemplate 은 SQLException 을 DataAccessException 으로 바꿔 던진다 */
    public static FailType classify(Throwable e) {
        if (e instanceof TransientDataAccessException) {
            return FailType.TRANSIENT;
        }
        if (e instanceof NonTransientDataAccessException) {
            return FailType.NONTRANSIENT;
        }
        return FailType.OTHER; // 커밋 실패(TransactionSystemException)·코드 오류 등
    }

    /** handle 부르기 전 */
    public void received(Kind kind) {
        add(kind, Outcome.RECV);
    }

    /** handle 이 정상 반환한 뒤(커밋까지 끝남) */
    public void handled(Kind kind, HandleResult result) {
        add(kind, switch (result.status()) {
            case ACCEPTED -> Outcome.OK;
            case DUPLICATE -> Outcome.DUP;
            case STALE -> Outcome.STALE;
            case REJECTED -> Outcome.REJ;
        });
    }

    /** handle 이 예외로 끝남(저장·커밋 실패 등) */
    public void failed(Kind kind, Throwable e) {
        add(kind, Outcome.FAIL);
        failTypes[classify(e).ordinal()].increment();
    }

    private void add(Kind kind, Outcome outcome) {
        counts[kind.ordinal()][outcome.ordinal()].increment();
    }

    /**
     * 지금 누적 값. 키 순서가 요약 줄의 순서다. 칸마다 따로 읽으므로 처리 중인 메시지가 있으면
     * recv 가 결과 합보다 클 수 있다(문서의 검산 조건).
     */
    public Snapshot snapshot() {
        return snapshot(stateLatency.snapshot());
    }

    /** 지연 칸은 요약 줄과 같은 스냅숏 하나에서 읽는다(lat_n = lat_b 합이 한 줄 안에서 맞게) */
    private Snapshot snapshot(LatencyHistogram.Snapshot latency) {
        Map<String, Long> values = new LinkedHashMap<>();
        for (Kind kind : Kind.values()) {
            String suffix = "_" + kind.name().toLowerCase(Locale.ROOT);
            for (Outcome outcome : Outcome.values()) {
                values.put(outcome.name().toLowerCase(Locale.ROOT) + suffix, counts[kind.ordinal()][outcome.ordinal()].sum());
            }
        }
        for (FailType type : FailType.values()) {
            values.put("fail_" + type.name().toLowerCase(Locale.ROOT), failTypes[type.ordinal()].sum());
        }
        for (RejectReason reason : RejectReason.values()) {
            values.put("rej_" + reason.name(), rejectedByReason.applyAsLong(reason));
        }
        values.put("lat_n", latency.total());      // #6: 여기부터 기존 키 뒤에 더한 것
        values.put("lat_neg", latency.negative());
        return new Snapshot(Collections.unmodifiableMap(values));
    }

    /**
     * 요약 로그 한 줄: "ingest_stats period_s=10 recv_state=… …". 키를 지우거나 이름을 바꾸지 않는다(측정 스크립트 약속).
     * 지연 백분위(lat_p*_s, lat_pmax_s)는 앞 줄 뒤의 주기 값이다. 그래서 요약 스레드 하나만 불러야 한다(synchronized 는 안전장치).
     */
    public synchronized String summaryLine(Duration period) {
        LatencyHistogram.Snapshot latency = stateLatency.snapshot();
        LatencyHistogram.Snapshot latencyPeriod = latency.minus(lastLatency);
        lastLatency = latency;
        StringBuilder line = new StringBuilder("ingest_stats period_s=")
                .append(BigDecimal.valueOf(period.toMillis(), 3).stripTrailingZeros().toPlainString());
        snapshot(latency).values().forEach((key, value) -> line.append(' ').append(key).append('=').append(value));
        line.append(" lat_max_s=").append(latency.maxSeconds())          // 누적, 정확한 값
                .append(" lat_p50_s=").append(latencyPeriod.percentile(50)) // 주기, 든 칸의 위 경계
                .append(" lat_p95_s=").append(latencyPeriod.percentile(95))
                .append(" lat_p99_s=").append(latencyPeriod.percentile(99))
                .append(" lat_pmax_s=").append(latencyPeriod.highest())
                .append(" lat_le_s=").append(String.join(",", LatencyHistogram.boundLabels()))
                .append(" lat_b=").append(latency.countsCsv());             // 누적, 칸별
        BrokerDropWatcher.Reading broker = brokerDrops.reading();           // #7: 기존 키 뒤에 더한 것
        line.append(" broker_dropped=").append(broker.last())               // 브로커 전체 누적, 못 받았으면 '-'
                .append(" broker_dropped_inc=").append(broker.increase());  // 앱 시작 뒤 누적 증가분(주기 값 아님)
        if (stateWriteMode != null) {
            appendStateFlush(line);                                         // #29: 기존 키 뒤에 더한 것
        }
        return line.toString();
    }

    /**
     * 상태 저장 방식과 묶음 저장 수 (#29, D37). 키 이름은 rej_·fail_ 로 시작하지 않는다: 측정 스크립트가 그 이름을 센다.
     * 값이 없으면 '-'(save_lat_max_s), 공백 없음. streak·keys_separate·pending 2개는 지금 값, 나머지는 누적(D19).
     */
    private void appendStateFlush(StringBuilder line) {
        StateFlushStats.Snapshot f = flushStats.get();
        line.append(" state_write_mode=").append(stateWriteMode.configValue())
                .append(" flush_n=").append(f.flushN())                      // DB 를 부른 flush 만(= ok + fail)
                .append(" flush_ok=").append(f.flushOk())
                .append(" flush_fail=").append(f.flushFail())
                .append(" flush_fail_transient=").append(f.failTransient())
                .append(" flush_fail_nontransient=").append(f.failNontransient())
                .append(" flush_fail_other=").append(f.failOther())
                .append(" flush_fail_streak=").append(f.failStreak())
                .append(" flush_rows_equip=").append(f.rowsEquip())
                .append(" flush_rows_line=").append(f.rowsLine())
                .append(" flush_rows_agv=").append(f.rowsAgv())
                .append(" flush_rows_event=").append(f.rowsEvent())
                .append(" flush_rows_dropped=").append(f.rowsDropped())
                .append(" flush_events_dropped=").append(f.eventsDropped())
                .append(" flush_keys_separate=").append(f.keysSeparate())
                .append(" flush_pending=").append(f.pendingKeys())
                .append(" flush_pending_events=").append(f.pendingEvents())
                .append(" flush_ms_sum=").append(f.msSum())
                .append(" flush_ms_max=").append(f.msMax())
                .append(" save_lat_n=").append(f.saveLatency().total())       // 커밋한 상태 행 수
                .append(" save_lat_max_s=").append(f.saveLatency().maxSeconds())
                .append(" save_lat_b=").append(f.saveLatency().countsCsv()); // 칸 경계는 lat_le_s 와 같다
    }

    /** 한 시점의 누적 값. 두 스냅숏의 차이 = 그 사이 주기 값 */
    public record Snapshot(Map<String, Long> values) {

        public long get(String key) {
            Long value = values.get(key);
            if (value == null) {
                throw new IllegalArgumentException("모르는 키: " + key);
            }
            return value;
        }

        public Snapshot minus(Snapshot earlier) {
            Map<String, Long> diff = new LinkedHashMap<>();
            values.forEach((key, value) -> diff.put(key, value - earlier.values.getOrDefault(key, 0L)));
            return new Snapshot(Collections.unmodifiableMap(diff));
        }
    }
}
