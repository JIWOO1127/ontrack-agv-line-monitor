package com.sfaas3.team3.alert.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** 판정 스레드 하나 (decision D-061): 작업 하나가 예외로 실패해도 스레드가 죽지 않고 다음 작업을 한다 */
class AlertWorkerTest {

    private final AlertWorker worker = new AlertWorker();

    @AfterEach
    void tearDown() {
        worker.close();
    }

    @Test
    void 알림_작업이_예외로_실패해도_다음_작업은_돈다() throws Exception {
        CountDownLatch done = new CountDownLatch(1);

        worker.submit(() -> {
            throw new IllegalStateException("판정 실패 흉내");
        });
        worker.submit(done::countDown);

        assertThat(done.await(2, TimeUnit.SECONDS)).isTrue();
    }

    @Test
    void 주기_판정이_예외로_실패해도_다음_주기에_다시_돈다() throws Exception {
        AtomicInteger runs = new AtomicInteger();
        CountDownLatch threeRuns = new CountDownLatch(3);

        worker.scheduleEvery(Duration.ofMillis(20), () -> {
            runs.incrementAndGet();
            threeRuns.countDown();
            throw new IllegalStateException("매번 실패");
        });

        assertThat(threeRuns.await(2, TimeUnit.SECONDS)).isTrue(); // 첫 실패 뒤에도 계속 불린다
        assertThat(runs.get()).isGreaterThanOrEqualTo(3);
    }

    @Test
    void 알림과_주기_판정은_같은_스레드_하나에서_돈다() throws Exception {
        String[] names = new String[2];
        CountDownLatch both = new CountDownLatch(2);

        worker.submit(() -> {
            names[0] = Thread.currentThread().getName();
            both.countDown();
        });
        worker.scheduleEvery(Duration.ofMillis(10), () -> {
            if (names[1] == null) {
                names[1] = Thread.currentThread().getName();
                both.countDown();
            }
        });

        assertThat(both.await(2, TimeUnit.SECONDS)).isTrue();
        assertThat(names[0]).isEqualTo(names[1]).isEqualTo("alert-worker");
    }
}
