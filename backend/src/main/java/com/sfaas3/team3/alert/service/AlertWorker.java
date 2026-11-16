package com.sfaas3.team3.alert.service;

import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 경보 판정 스레드 하나 (decision D-061). M8 알림 처리와 1초 판정이 모두 여기서 차례로 돈다.
 * - M8의 저장 트랜잭션과 떨어져 있다: 경보 저장이 실패해도 M8 저장이 롤백되지 않고, M8 처리도 기다리지 않는다
 * - 작업 하나가 예외로 실패해도 로그만 남기고 다음 작업을 한다
 *   (scheduleAtFixedRate는 예외가 나가면 다음 실행을 멈추므로 안에서 잡는다)
 */
public class AlertWorker implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(AlertWorker.class);

    private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "alert-worker");
        thread.setDaemon(true);
        return thread;
    });

    public void submit(Runnable task) {
        executor.execute(() -> runSafely(task));
    }

    public void scheduleEvery(Duration period, Runnable task) {
        long millis = period.toMillis();
        executor.scheduleAtFixedRate(() -> runSafely(task), millis, millis, TimeUnit.MILLISECONDS);
    }

    private static void runSafely(Runnable task) {
        try {
            task.run();
        } catch (RuntimeException e) {
            log.error("경보 판정 실패 (다음 작업은 계속한다)", e);
        }
    }

    @Override
    public void close() {
        executor.shutdownNow();
    }
}
