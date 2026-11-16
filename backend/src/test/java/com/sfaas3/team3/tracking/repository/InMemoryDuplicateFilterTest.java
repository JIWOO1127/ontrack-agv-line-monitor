package com.sfaas3.team3.tracking.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.sfaas3.team3.tracking.support.MutableClock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;

/** 중복 확인 메모리 구현 (decision D-049). Redis 구현도 같은 테스트를 통과해야 한다. */
class InMemoryDuplicateFilterTest {

    private static final Duration TTL = Duration.ofMinutes(10);

    private final MutableClock clock = new MutableClock(Instant.parse("2026-11-16T01:00:00Z"));
    private final InMemoryDuplicateFilter filter = new InMemoryDuplicateFilter(clock);

    @Test
    void 같은_키를_두_번_넣으면_두_번째는_false() {
        assertThat(filter.firstTime("msg-1", TTL)).isTrue();
        assertThat(filter.firstTime("msg-1", TTL)).isFalse();
    }

    @Test
    void 다른_키는_각각_true() {
        assertThat(filter.firstTime("msg-1", TTL)).isTrue();
        assertThat(filter.firstTime("msg-2", TTL)).isTrue();
    }

    @Test
    void 동시에_같은_키로_불러도_true는_한_번만() throws Exception {
        int threads = 16;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        try {
            List<Future<Boolean>> results = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                Callable<Boolean> call = () -> {
                    ready.countDown();
                    go.await(); // 모두 준비된 뒤 한꺼번에 출발
                    return filter.firstTime("same", TTL);
                };
                results.add(pool.submit(call));
            }
            ready.await();
            go.countDown();
            long trues = 0;
            for (Future<Boolean> r : results) {
                if (r.get()) {
                    trues++;
                }
            }
            assertThat(trues).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void 보관_시간이_지나면_다시_처음으로_본다() {
        filter.firstTime("msg-1", TTL);

        clock.advance(TTL.minusMillis(1));
        assertThat(filter.firstTime("msg-1", TTL)).isFalse();

        clock.advance(Duration.ofMillis(1)); // 정확히 TTL: 기억이 끝남
        assertThat(filter.firstTime("msg-1", TTL)).isTrue();
    }

    @Test
    void 끝난_키는_일정_횟수마다_지워진다() {
        filter.firstTime("old", Duration.ofSeconds(1));
        clock.advance(Duration.ofSeconds(2));

        for (int i = 1; i < InMemoryDuplicateFilter.CLEANUP_EVERY; i++) { // 첫 호출 포함 CLEANUP_EVERY번째에 지움
            filter.firstTime("new-" + i, TTL);
        }

        assertThat(filter.size()).isEqualTo(InMemoryDuplicateFilter.CLEANUP_EVERY - 1);
    }
}
