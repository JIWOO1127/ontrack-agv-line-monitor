package com.sfaas3.team3.tracking.service;

import com.sfaas3.team3.tracking.dto.RejectReason;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.ToLongFunction;
import org.springframework.dao.NonTransientDataAccessException;
import org.springframework.dao.TransientDataAccessException;

/**
 * 받은 메시지의 처리 결과 개수 (#5 PR4-a). 요약 로그 한 줄로 내보낸다(형식: docs/measure/ingest-stats-log.md).
 *
 * <p>개수는 앱 시작 뒤 누적이고 비우지 않는다(D19). 주기 값은 읽는 쪽이 앞 스냅숏과의 차이로 구한다.
 * 메시지마다 하는 일은 LongAdder 증가뿐이다(잠금 없음). 싱글톤에서 여러 스레드가 같이 써도 된다.
 * 거부 이유별 개수는 새로 세지 않고 TrackingService 가 이미 세는 값을 읽는다.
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

    /** @param rejectedByReason 거부 이유별 누적 개수(TrackingService::rejectedCount) */
    public IngestStats(ToLongFunction<RejectReason> rejectedByReason) {
        this.rejectedByReason = rejectedByReason;
        for (LongAdder[] row : counts) {
            for (int i = 0; i < row.length; i++) {
                row[i] = new LongAdder();
            }
        }
        for (int i = 0; i < failTypes.length; i++) {
            failTypes[i] = new LongAdder();
        }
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
        return new Snapshot(Collections.unmodifiableMap(values));
    }

    /** 요약 로그 한 줄: "ingest_stats period_s=10 recv_state=… …". 키를 지우거나 이름을 바꾸지 않는다(측정 스크립트 약속) */
    public String summaryLine(Duration period) {
        StringBuilder line = new StringBuilder("ingest_stats period_s=")
                .append(BigDecimal.valueOf(period.toMillis(), 3).stripTrailingZeros().toPlainString());
        snapshot().values().forEach((key, value) -> line.append(' ').append(key).append('=').append(value));
        return line.toString();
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
