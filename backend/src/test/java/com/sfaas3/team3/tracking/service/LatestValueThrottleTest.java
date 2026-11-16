package com.sfaas3.team3.tracking.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.sfaas3.team3.tracking.support.MutableClock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * 키마다 초당 2번(0.5초 간격)까지만 내보내고, 그 사이 값은 마지막 것만 남긴다 (계약 §4, AGENTS.md §8, decision D-051).
 * 시간은 MutableClock으로 움직인다. 0.1초마다 flushDue()를 부르는 타이머를 흉내 낸다.
 */
class LatestValueThrottleTest {

    private static final Instant T0 = Instant.parse("2026-11-16T01:00:00Z");

    private final MutableClock clock = new MutableClock(T0);
    private final LatestValueThrottle<String> throttle = new LatestValueThrottle<>(clock, Duration.ofMillis(500));
    private final List<String> sent = new ArrayList<>();

    @Test
    void 처음_값은_바로_나간다() {
        assertThat(throttle.offer("AGV-B01", "v1")).contains("v1");
    }

    @Test
    void 일초에_다섯_번_바뀌면_그_일초_안에는_두_번만_나가고_마지막_값은_다음_차례에_나간다() {
        // 0.0, 0.2, 0.4, 0.6, 0.8초에 값이 바뀐다. 0.1초마다 타이머가 돈다
        for (int tick = 0; tick < 10; tick++) { // 0.0 ~ 0.9초
            if (tick % 2 == 0) {
                throttle.offer("AGV-B01", "v" + (tick / 2 + 1)).ifPresent(sent::add);
            }
            sent.addAll(throttle.flushDue());
            clock.advance(Duration.ofMillis(100));
        }

        assertThat(sent).containsExactly("v1", "v3"); // 1초 안에는 2번. v2는 v3에 덮여 버려짐

        sent.addAll(throttle.flushDue()); // 1.0초
        assertThat(sent).containsExactly("v1", "v3", "v5"); // 마지막 값은 빠지지 않는다
    }

    @Test
    void 일초가_지나면_다시_바로_나간다() {
        throttle.offer("AGV-B01", "v1");
        throttle.offer("AGV-B01", "v2"); // 0.5초 안: 기다림
        clock.advance(Duration.ofSeconds(1));
        throttle.flushDue(); // v2 나감

        clock.advance(Duration.ofSeconds(1));
        assertThat(throttle.offer("AGV-B01", "v3")).contains("v3");
    }

    @Test
    void 키마다_따로_센다() {
        assertThat(throttle.offer("AGV-B01", "b1")).contains("b1");
        assertThat(throttle.offer("AGV-B02", "c1")).contains("c1");
        assertThat(throttle.offer("AGV-B01", "b2")).isEmpty();
    }

    @Test
    void 기다리는_값이_없으면_타이머는_아무것도_내보내지_않는다() {
        throttle.offer("AGV-B01", "v1");
        clock.advance(Duration.ofSeconds(1));

        assertThat(throttle.flushDue()).isEmpty();
    }
}
