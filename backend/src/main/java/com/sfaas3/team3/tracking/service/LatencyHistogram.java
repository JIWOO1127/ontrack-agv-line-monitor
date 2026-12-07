package com.sfaas3.team3.tracking.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.StringJoiner;
import java.util.concurrent.atomic.LongAccumulator;
import java.util.concurrent.atomic.LongAdder;

/**
 * 상태 지연(수신 시각 − ts) 히스토그램 (#6 PR4-b). 형식: docs/measure/ingest-stats-log.md.
 *
 * <p>구간은 (아래 경계, 위 경계]다. 경계와 같은 값은 그 경계 칸에 들어간다. 마지막 경계(700초)보다 크면 넘침 칸.
 * 경계는 D24(1–1.5–2–3–5–7 반복): 통과 기준 1초(p99 ≤ 1)·5초(최대 &lt; 5)가 경계라 그 판정은 구간 폭과 관계없이 맞다.
 * 음수(0~5초 미래 ts, D22)는 첫 칸에 넣고 따로도 센다.
 *
 * <p>개수는 비우지 않는다(누적, D19). 주기 값은 두 스냅숏의 차이로 구한다.
 * 기록은 LongAdder 증가와 경계 30개 이진 탐색뿐이다(잠금 없음). 여러 스레드가 같이 써도 된다.
 */
public final class LatencyHistogram {

    /** 위 경계(초). 문자열 그대로 요약 로그 lat_le_s 와 백분위 값으로 쓴다 */
    private static final List<String> BOUND_LABELS = List.of(
            "0.01", "0.015", "0.02", "0.03", "0.05", "0.07", "0.1", "0.15", "0.2", "0.3", "0.5", "0.7",
            "1", "1.5", "2", "3", "5", "7", "10", "15", "20", "30", "50", "70", "100", "150", "200", "300",
            "500", "700");
    /** 넘침 칸(마지막 경계보다 큼)의 위 경계 표시 */
    static final String OVERFLOW = "inf";
    /** 표본이 없을 때 표시 */
    static final String NONE = "-";

    /** 비교는 ns 정수로 한다(소수 비교 오차 없음) */
    private static final long[] BOUNDS_NANOS = BOUND_LABELS.stream()
            .mapToLong(s -> new BigDecimal(s).movePointRight(9).longValueExact())
            .toArray();
    private static final int BUCKETS = BOUNDS_NANOS.length + 1;

    private final LongAdder[] counts = new LongAdder[BUCKETS];
    private final LongAdder negative = new LongAdder();
    private final LongAccumulator maxNanos = new LongAccumulator(Math::max, Long.MIN_VALUE);

    public LatencyHistogram() {
        for (int i = 0; i < BUCKETS; i++) {
            counts[i] = new LongAdder();
        }
    }

    public static List<String> boundLabels() {
        return BOUND_LABELS;
    }

    public void record(Duration latency) {
        long nanos = latency.toNanos(); // 292년을 넘지 않으므로 넘치지 않는다
        counts[bucketOf(nanos)].increment();
        if (nanos < 0) {
            negative.increment(); // 칸 다음에 센다. snapshot 은 반대 순서로 읽어 negative ≤ 0번 칸이 늘 맞다
        }
        maxNanos.accumulate(nanos);
    }

    /** nanos 이상인 첫 경계의 칸. 음수는 0번 칸, 마지막 경계보다 크면 넘침 칸 */
    static int bucketOf(long nanos) {
        int i = Arrays.binarySearch(BOUNDS_NANOS, nanos);
        return i >= 0 ? i : -(i + 1); // 없으면 "nanos 보다 큰 첫 경계"의 자리
    }

    /** 칸마다 따로 읽으므로 기록 중이면 한 순간의 값이 아닐 수 있다. total 은 counts 합이라 한 스냅숏 안에서는 맞다 */
    public Snapshot snapshot() {
        long neg = negative.sum(); // 칸보다 먼저 읽는다(record 와 반대 순서)
        long[] values = new long[BUCKETS];
        for (int i = 0; i < BUCKETS; i++) {
            values[i] = counts[i].sum();
        }
        return new Snapshot(values, neg, maxNanos.get());
    }

    /**
     * 한 시점의 누적 값(또는 두 스냅숏의 차이).
     *
     * @param maxNanos 누적 최대. 표본이 없으면 Long.MIN_VALUE. 차이 스냅숏에서는 뜻이 없다(주기 최대는 highest)
     */
    public record Snapshot(long[] counts, long negative, long maxNanos) {

        public Snapshot {
            counts = counts.clone(); // 밖에서 배열을 바꿔도 스냅숏은 그대로
        }

        @Override
        public long[] counts() {
            return counts.clone();
        }

        public long count(int bucket) {
            return counts[bucket];
        }

        public long total() {
            return Arrays.stream(counts).sum();
        }

        public Snapshot minus(Snapshot earlier) {
            long[] diff = new long[counts.length];
            for (int i = 0; i < counts.length; i++) {
                diff[i] = counts[i] - earlier.counts[i];
            }
            return new Snapshot(diff, negative - earlier.negative, maxNanos);
        }

        /**
         * 백분위가 든 칸의 위 경계. 순위는 nearest-rank ceil(p/100 × n)(tools/loadtest/analyze.py percentile 과 같음).
         * 진짜 값은 이 값보다 작거나 같다. 표본이 없으면 "-", 넘침 칸이면 "inf"
         */
        public String percentile(int p) {
            long n = total();
            if (n == 0) {
                return NONE;
            }
            long rank = Math.max(1, (p * n + 99) / 100); // 정수로 올림
            long cumulative = 0;
            for (int i = 0; i < counts.length; i++) {
                cumulative += counts[i];
                if (cumulative >= rank) {
                    return upperBound(i);
                }
            }
            return upperBound(counts.length - 1); // 오지 않는다(cumulative 가 끝에서 n)
        }

        /** 수가 있는 가장 높은 칸의 위 경계. 차이 스냅숏이면 "그 주기 최대가 든 칸" */
        public String highest() {
            for (int i = counts.length - 1; i >= 0; i--) {
                if (counts[i] > 0) {
                    return upperBound(i);
                }
            }
            return NONE;
        }

        /** 누적 최대(정확한 값, 초, ms 까지). 표본이 없으면 "-" */
        public String maxSeconds() {
            if (maxNanos == Long.MIN_VALUE) {
                return NONE;
            }
            return BigDecimal.valueOf(maxNanos, 9).setScale(3, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString();
        }

        /** 칸별 수를 쉼표로 이은 것(lat_b). 칸 수 = 경계 수 + 1 */
        public String countsCsv() {
            StringJoiner joiner = new StringJoiner(",");
            for (long c : counts) {
                joiner.add(Long.toString(c));
            }
            return joiner.toString();
        }

        private static String upperBound(int bucket) {
            return bucket < BOUND_LABELS.size() ? BOUND_LABELS.get(bucket) : OVERFLOW;
        }
    }
}
