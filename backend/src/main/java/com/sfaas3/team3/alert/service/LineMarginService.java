package com.sfaas3.team3.alert.service;

import com.sfaas3.team3.alert.domain.AlertLevel;
import com.sfaas3.team3.alert.domain.LineMarginSample;
import com.sfaas3.team3.alert.domain.MarginCalc;
import com.sfaas3.team3.alert.dto.LineMarginResponse;
import com.sfaas3.team3.alert.repository.LineMarginRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.annotation.Transactional;

/**
 * 정지 위험 여유시간 이력 (T3-100, docs/api/line-margins.md).
 *
 * <p>저장: 1초 판정(AlertWorker 스레드)이 offer를 부르면 5초 칸이 바뀔 때만 1건을 대기열에 넣고 바로 돌아온다.
 * 저장은 별도 스레드 하나(line-margin-writer)가 한다. DB가 느리거나 실패해도 판정을 막지 않는다.
 * 대기열이 차면 그 건은 버리고 경고 로그를 남긴다. 화면 전송(/topic/alerts)과는 별개 경로다.
 * at은 5초 칸의 시작 시각이라 실제 계산 시각과 최대 1초(판정 주기) 차이가 난다.
 */
public class LineMarginService implements LineMarginRecorder, AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(LineMarginService.class);
    /** 이력 간격(초). 5초 칸의 시작 시각을 at으로 쓴다 */
    static final long BUCKET_SECONDS = 5;
    /** 대기열 기본 크기: 5초 × 720 = 1시간 분량을 DB가 멈춰도 들고 있는다 */
    public static final int DEFAULT_QUEUE_CAPACITY = 720;
    /** 이력 조회 기간 상한 (11/21 결정) */
    static final Duration MAX_MARGIN_PERIOD = Duration.ofHours(24);

    private final LineMarginRepository repository;
    private final Executor writer;
    // 마지막으로 대기열에 넣은 5초 칸. 판정 스레드 하나에서만 바꾸지만 싱글톤 공유 상태라 원자 참조로 둔다 (AGENTS.md §5)
    private final AtomicReference<Instant> lastBucket = new AtomicReference<>();

    /** @param writer 저장을 실행할 곳. 운영은 create()의 단일 스레드, 시험은 바로 실행 */
    LineMarginService(LineMarginRepository repository, Executor writer) {
        this.repository = repository;
        this.writer = writer;
    }

    /** 저장 스레드 하나 + 크기가 정해진 대기열. 차면 버린다(판정 스레드를 막지 않는다) */
    public static LineMarginService create(LineMarginRepository repository, int queueCapacity) {
        ThreadPoolExecutor executor = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(queueCapacity), r -> {
                    Thread thread = new Thread(r, "line-margin-writer");
                    thread.setDaemon(true);
                    return thread;
                }, (task, pool) -> log.warn("여유 이력 대기열이 가득 차 1건을 버림 (DB 확인 필요)"));
        return new LineMarginService(repository, executor);
    }

    @Override
    public void offer(Instant now, MarginCalc calc, AlertLevel level) {
        if (calc == null) {
            return; // 계산할 수 없는 순간은 남기지 않는다(그래프 빈칸). 이 칸은 다음 판정에서 다시 본다
        }
        Instant bucket = bucketOf(now);
        if (bucket.equals(lastBucket.getAndSet(bucket))) {
            return; // 이 5초 칸은 이미 넣었다
        }
        LineMarginSample sample = LineMarginSample.of(bucket, calc, level);
        writer.execute(() -> insert(sample));
    }

    private void insert(LineMarginSample sample) {
        try {
            repository.insert(sample);
        } catch (RuntimeException e) { // 저장 실패는 판정과 무관하다: 로그만 남기고 다음 칸을 저장한다
            log.warn("여유 이력 저장 실패 at={}", sample.at(), e);
        }
    }

    /**
     * 그래프용 여유 이력. from 포함, to 제외, 시각순. 기간은 24시간(17,280행) 이하. 어기면 400 VALIDATION_ERROR.
     * 판정 스레드와 상관없이 HTTP 스레드에서 읽기만 한다.
     */
    @Transactional(readOnly = true)
    public List<LineMarginResponse> findMargins(String from, String to) {
        Period period = Period.parse(from, to, MAX_MARGIN_PERIOD, "24시간");
        return repository.findBetween(period.from(), period.to()).stream().map(LineMarginResponse::from).toList();
    }

    /** 5초 칸의 시작 시각 (…:00, :05, :10 …) */
    static Instant bucketOf(Instant now) {
        long second = now.getEpochSecond();
        return Instant.ofEpochSecond(second - Math.floorMod(second, BUCKET_SECONDS));
    }

    @Override
    public void close() {
        if (writer instanceof ExecutorService executor) {
            executor.shutdown(); // 대기열에 남은 건은 끝까지 저장하고 멈춘다(데몬 스레드라 종료를 막지 않음)
        }
    }
}
