package com.sfaas3.team3.tracking.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.sfaas3.team3.tracking.dto.RejectReason;
import com.sfaas3.team3.tracking.service.IngestStats.Kind;
import java.time.Duration;
import java.util.EnumMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.transaction.TransactionSystemException;

/** #5 PR4-a: 처리 결과 카운터와 요약 줄. 실제 시간을 기다리지 않고 요약 줄 메서드를 직접 부른다. */
class IngestStatsTest {

    /** 거부 이유별 개수는 TrackingService 가 센다. 여기서는 가짜 값으로 둔다 */
    private final Map<RejectReason, Long> rejectedByReason = new EnumMap<>(RejectReason.class);
    private final IngestStats stats = new IngestStats(r -> rejectedByReason.getOrDefault(r, 0L));

    @Test
    void kindIsStateForSnapshotTopicsAndEventOtherwise() {
        assertThat(IngestStats.kindOf("ontrack/v1/equip/Q-CV1/status")).isEqualTo(Kind.STATE);
        assertThat(IngestStats.kindOf("ontrack/v1/equip/Q-CV1/data")).isEqualTo(Kind.STATE);
        assertThat(IngestStats.kindOf("ontrack/v1/line/Q1/status")).isEqualTo(Kind.STATE);
        assertThat(IngestStats.kindOf("uagv/v2/ontrack/AGV-B01/state")).isEqualTo(Kind.STATE);
        assertThat(IngestStats.kindOf("ontrack/v1/equip/S2-EQ1/event")).isEqualTo(Kind.EVENT);
        assertThat(IngestStats.kindOf("ontrack/v1/vehicle/event")).isEqualTo(Kind.EVENT);
        assertThat(IngestStats.kindOf("ontrack/v1/fms/task")).isEqualTo(Kind.EVENT);
        assertThat(IngestStats.kindOf("ontrack/v1/fms/assignment")).isEqualTo(Kind.EVENT);
    }

    @Test
    void allKeysAppearInFixedOrderEvenWhenZero() {
        assertThat(stats.summaryLine(Duration.ofSeconds(10))).isEqualTo("ingest_stats period_s=10"
                + " recv_state=0 ok_state=0 dup_state=0 stale_state=0 rej_state=0 fail_state=0"
                + " recv_event=0 ok_event=0 dup_event=0 stale_event=0 rej_event=0 fail_event=0"
                + " fail_transient=0 fail_nontransient=0 fail_other=0"
                + " rej_MALFORMED=0 rej_UNKNOWN_TOPIC=0 rej_MISSING_FIELD=0 rej_UNKNOWN_ID=0"
                + " rej_INVALID_VALUE=0 rej_FUTURE_TS=0");
    }

    @Test
    void countsByKindAndResult() {
        stats.received(Kind.STATE);
        stats.handled(Kind.STATE, HandleResult.accepted());
        stats.received(Kind.EVENT);
        stats.handled(Kind.EVENT, HandleResult.duplicate());
        stats.received(Kind.EVENT);
        stats.handled(Kind.EVENT, HandleResult.stale());
        stats.received(Kind.STATE);
        stats.handled(Kind.STATE, HandleResult.rejected(RejectReason.FUTURE_TS));
        rejectedByReason.put(RejectReason.FUTURE_TS, 1L);

        IngestStats.Snapshot s = stats.snapshot();
        assertThat(s.get("recv_state")).isEqualTo(2);
        assertThat(s.get("ok_state")).isEqualTo(1);
        assertThat(s.get("rej_state")).isEqualTo(1);
        assertThat(s.get("recv_event")).isEqualTo(2);
        assertThat(s.get("dup_event")).isEqualTo(1);
        assertThat(s.get("stale_event")).isEqualTo(1);
        assertThat(s.get("rej_FUTURE_TS")).isEqualTo(1);
    }

    @Test
    void countsAreCumulativeAndNotResetBySummary() {
        stats.received(Kind.STATE);
        stats.handled(Kind.STATE, HandleResult.accepted());
        stats.summaryLine(Duration.ofSeconds(10));
        stats.received(Kind.STATE);
        stats.handled(Kind.STATE, HandleResult.accepted());

        assertThat(stats.summaryLine(Duration.ofSeconds(10))).contains(" recv_state=2 ok_state=2 ");
    }

    @Test
    void differenceBetweenSnapshotsGivesPeriodValues() {
        stats.received(Kind.EVENT);
        stats.handled(Kind.EVENT, HandleResult.accepted());
        IngestStats.Snapshot before = stats.snapshot();
        stats.received(Kind.EVENT);
        stats.handled(Kind.EVENT, HandleResult.accepted());
        stats.received(Kind.EVENT);
        stats.handled(Kind.EVENT, HandleResult.accepted());

        IngestStats.Snapshot period = stats.snapshot().minus(before);
        assertThat(period.get("ok_event")).isEqualTo(2);
        assertThat(period.get("recv_state")).isZero();
        assertThat(before.get("ok_event")).isEqualTo(1); // 스냅숏은 찍은 때 값 그대로
    }

    /**
     * 실패 종류는 Spring 예외 분류(spring-tx 7.0.10, javap 로 확인)를 그대로 따른다.
     * CannotGetJdbcConnectionException → DataAccessResourceFailureException → NonTransientDataAccessResourceException
     * → NonTransientDataAccessException. TransactionSystemException → TransactionException(DataAccessException 아님).
     */
    @Test
    void failureTypeFollowsSpringClassification() {
        fail(new QueryTimeoutException("timeout"));                                 // transient
        fail(new DataIntegrityViolationException("value too long"));                // nontransient
        fail(new CannotGetJdbcConnectionException("db down"));                      // nontransient (DB 연결 실패)
        fail(new TransactionSystemException("commit failed"));                      // other
        fail(new IllegalStateException("bug"));                                     // other

        IngestStats.Snapshot s = stats.snapshot();
        assertThat(s.get("fail_state")).isEqualTo(5);
        assertThat(s.get("fail_transient")).isEqualTo(1);
        assertThat(s.get("fail_nontransient")).isEqualTo(2);
        assertThat(s.get("fail_other")).isEqualTo(2);
    }

    @Test
    void connectionFailureCountsAsNontransient() {
        assertThat(IngestStats.classify(new CannotGetJdbcConnectionException("db down")))
                .isEqualTo(IngestStats.FailType.NONTRANSIENT);
    }

    @Test
    void commitFailureCountsAsOther() {
        assertThat(IngestStats.classify(new TransactionSystemException("commit failed")))
                .isEqualTo(IngestStats.FailType.OTHER);
    }

    @Test
    void periodBelowOneSecondKeepsFraction() {
        assertThat(stats.summaryLine(Duration.ofMillis(500))).startsWith("ingest_stats period_s=0.5 ");
    }

    private void fail(RuntimeException e) {
        stats.received(Kind.STATE);
        stats.failed(Kind.STATE, e);
    }
}
