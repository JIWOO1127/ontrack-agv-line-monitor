package com.sfaas3.team3.tracking.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

/** #6 PR4-b: 상태 지연 히스토그램. 구간은 (아래 경계, 위 경계], 백분위는 그 값이 든 구간의 위 경계(D24). */
class LatencyHistogramTest {

    private final LatencyHistogram histogram = new LatencyHistogram();

    /** D24 확정(2026-12-07): 1–1.5–2–3–5–7 반복. 바꾸면 요약 로그를 읽는 스크립트가 영향을 받는다 */
    @Test
    void boundsAreFixedByD24() {
        assertThat(LatencyHistogram.boundLabels()).containsExactly(
                "0.01", "0.015", "0.02", "0.03", "0.05", "0.07", "0.1", "0.15", "0.2", "0.3", "0.5", "0.7",
                "1", "1.5", "2", "3", "5", "7", "10", "15", "20", "30", "50", "70", "100", "150", "200", "300",
                "500", "700");
    }

    /** 기준선 범위(×1 p99 0.070초 ~ ×20 최대 215.8초)를 덮고, 통과 기준 1초·5초가 경계다 */
    @Test
    void boundsCoverBaselineAndContainPassCriteria() {
        List<BigDecimal> bounds = LatencyHistogram.boundLabels().stream().map(BigDecimal::new).toList();
        assertThat(bounds).isSortedAccordingTo(BigDecimal::compareTo).doesNotHaveDuplicates();
        assertThat(bounds.getFirst()).isLessThanOrEqualTo(new BigDecimal("0.070"));
        assertThat(bounds.getLast()).isGreaterThanOrEqualTo(new BigDecimal("215.8"));
        assertThat(bounds).contains(BigDecimal.ONE, new BigDecimal("5"));
    }

    @Test
    void valueEqualToBoundGoesToBucketBelowIt() {
        histogram.record(Duration.ofSeconds(1));
        histogram.record(Duration.ofSeconds(1).plusNanos(1));
        histogram.record(Duration.ofSeconds(5));

        LatencyHistogram.Snapshot s = histogram.snapshot();
        assertThat(s.count(bucket("1"))).isEqualTo(1);   // (0.7, 1]
        assertThat(s.count(bucket("1.5"))).isEqualTo(1); // (1, 1.5]
        assertThat(s.count(bucket("5"))).isEqualTo(1);   // (3, 5]: 정확히 5초는 5 이하 칸
        assertThat(s.count(bucket("7"))).isZero();
    }

    @Test
    void zeroGoesToFirstBucket() {
        histogram.record(Duration.ZERO);

        LatencyHistogram.Snapshot s = histogram.snapshot();
        assertThat(s.count(0)).isEqualTo(1);
        assertThat(s.negative()).isZero();
    }

    /** D22: 0~5초 미래 ts 는 받으므로 지연이 음수일 수 있다. 첫 칸에 넣고 따로도 센다 */
    @Test
    void negativeGoesToFirstBucketAndIsCountedSeparately() {
        histogram.record(Duration.ofMillis(-500));

        LatencyHistogram.Snapshot s = histogram.snapshot();
        assertThat(s.count(0)).isEqualTo(1);
        assertThat(s.negative()).isEqualTo(1);
        assertThat(s.total()).isEqualTo(1);
    }

    @Test
    void aboveLastBoundGoesToOverflowAndIsReportedAsInf() {
        histogram.record(Duration.ofSeconds(1000));

        LatencyHistogram.Snapshot s = histogram.snapshot();
        assertThat(s.count(LatencyHistogram.boundLabels().size())).isEqualTo(1);
        assertThat(s.percentile(50)).isEqualTo("inf");
        assertThat(s.highest()).isEqualTo("inf");
    }

    /** nearest-rank: ceil(p/100 × n)번째 값이 든 구간의 위 경계. tools/loadtest/analyze.py percentile 과 같은 순위 */
    @Test
    void percentileIsUpperBoundOfBucketHoldingNearestRank() {
        record(99, Duration.ofMillis(40));
        record(1, Duration.ofSeconds(2));

        LatencyHistogram.Snapshot s = histogram.snapshot();
        assertThat(s.percentile(50)).isEqualTo("0.05");
        assertThat(s.percentile(99)).isEqualTo("0.05"); // 99번째 = 0.04초
        assertThat(s.highest()).isEqualTo("2");

        record(1, Duration.ofSeconds(2)); // 101개: ceil(0.99 × 101) = 100번째 = 2초
        assertThat(histogram.snapshot().percentile(99)).isEqualTo("2");
    }

    @Test
    void emptyReportsDash() {
        LatencyHistogram.Snapshot s = histogram.snapshot();
        assertThat(s.total()).isZero();
        assertThat(s.percentile(50)).isEqualTo("-");
        assertThat(s.highest()).isEqualTo("-");
        assertThat(s.maxSeconds()).isEqualTo("-");
    }

    /** 누적 최대는 구간이 아니라 정확한 값(ms 단위) */
    @Test
    void cumulativeMaxIsExactInMillis() {
        histogram.record(Duration.ofNanos(69_840_000));
        histogram.record(Duration.ofMillis(172));
        histogram.record(Duration.ofMillis(50));

        assertThat(histogram.snapshot().maxSeconds()).isEqualTo("0.172");
    }

    @Test
    void onlyNegativeSamplesGiveNegativeMax() {
        histogram.record(Duration.ofMillis(-1500));

        assertThat(histogram.snapshot().maxSeconds()).isEqualTo("-1.5");
    }

    /** D19: 비우지 않는다. 두 스냅숏의 차이가 그 사이 주기 값이다 */
    @Test
    void differenceGivesPeriodAndCumulativeNeverDecreases() {
        record(3, Duration.ofMillis(40));
        histogram.record(Duration.ofMillis(-10));
        LatencyHistogram.Snapshot before = histogram.snapshot();
        histogram.record(Duration.ofSeconds(6));

        LatencyHistogram.Snapshot after = histogram.snapshot();
        LatencyHistogram.Snapshot period = after.minus(before);
        assertThat(period.total()).isEqualTo(1);
        assertThat(period.negative()).isZero();
        assertThat(period.percentile(50)).isEqualTo("7");
        assertThat(period.highest()).isEqualTo("7");
        assertThat(after.total()).isEqualTo(5);
        assertThat(before.total()).isEqualTo(4); // 스냅숏은 찍은 때 값 그대로
    }

    @Test
    void countsAreJoinedWithCommas() {
        histogram.record(Duration.ZERO);
        histogram.record(Duration.ofSeconds(1000));

        String counts = histogram.snapshot().countsCsv();
        assertThat(counts.split(",")).hasSize(LatencyHistogram.boundLabels().size() + 1);
        assertThat(counts).startsWith("1,0,").endsWith(",0,1");
    }

    private void record(int times, Duration latency) {
        for (int i = 0; i < times; i++) {
            histogram.record(latency);
        }
    }

    private static int bucket(String upperBound) {
        return LatencyHistogram.boundLabels().indexOf(upperBound);
    }
}
