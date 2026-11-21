package com.sfaas3.team3.alert.service;

import static com.sfaas3.team3.alert.support.AlertFixtures.T0;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import com.sfaas3.team3.alert.domain.AlertLevel;
import com.sfaas3.team3.alert.domain.LineMarginSample;
import com.sfaas3.team3.alert.domain.LineStopCause;
import com.sfaas3.team3.alert.domain.MarginCalc;
import com.sfaas3.team3.alert.domain.MarginState;
import com.sfaas3.team3.alert.repository.LineMarginRepository;
import com.sfaas3.team3.alert.support.InMemoryLineMarginRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * 여유시간 이력 저장 (T3-100 §3). 1초 판정이 offer를 부르면 5초 칸이 바뀔 때만 1건을 별도 스레드로 저장한다.
 * DB가 느리거나 실패해도 offer는 바로 돌아와야 한다(1초 판정을 막지 않음).
 */
class LineMarginServiceTest {

    private static final double INF = Double.POSITIVE_INFINITY;
    private final InMemoryLineMarginRepository repository = new InMemoryLineMarginRepository();
    private LineMarginService service;

    @AfterEach
    void tearDown() {
        if (service != null) {
            service.close();
        }
    }

    /** 여유 = 176 − 120 = 56, 셀 쪽 결정 */
    private static MarginCalc calc() {
        return new MarginCalc(1, 2, 124, 52, 176, 120, 18.4, 120, false, false, LineStopCause.CELL_FULL);
    }

    /** 저장을 offer 스레드에서 바로 한다(순서 확인용) */
    private LineMarginService direct(LineMarginRepository repo) {
        return new LineMarginService(repo, Runnable::run);
    }

    @Test
    void 매초_불러도_5초_칸마다_1건이고_at은_칸의_시작_시각() {
        service = direct(repository);

        for (int s = 0; s <= 11; s++) {
            service.offer(T0.plusSeconds(s).plusMillis(300), calc(), AlertLevel.WARNING);
        }

        assertThat(repository.rows()).extracting(LineMarginSample::at)
                .containsExactly(T0, T0.plusSeconds(5), T0.plusSeconds(10));
    }

    @Test
    void 계산_값을_초로_바꿔_저장한다_여유는_내림_나머지는_반올림() {
        service = direct(repository);

        service.offer(T0.plusSeconds(7), new MarginCalc(1, 2, 124, 52, 176.6, 120.5, 18.4, 120.5, false, false,
                LineStopCause.CELL_FULL), AlertLevel.WARNING);

        assertThat(repository.rows()).containsExactly(new LineMarginSample(T0.plusSeconds(5), 56,
                MarginState.NUMBER, AlertLevel.WARNING, LineStopCause.CELL_FULL, 177, 121, 18, 121, 1));
    }

    @Test
    void 무한대는_null과_margin_state_열린_경보가_없으면_level은_null() {
        service = direct(repository);

        service.offer(T0, new MarginCalc(2, 2, 124, 52, 52, INF, INF, 0, false, false, LineStopCause.AGV_SHORTAGE),
                null);

        LineMarginSample s = repository.rows().getFirst();
        assertThat(s.marginS()).isNull();
        assertThat(s.marginState()).isEqualTo(MarginState.CANNOT_CLEAR);
        assertThat(s.tClearS()).isNull();
        assertThat(s.etaAgvS()).isNull();
        assertThat(s.level()).isNull();
    }

    @Test
    void 같은_칸에_두_번_와도_1건이고_재시작해서_같은_칸에_와도_1건() {
        service = direct(repository);
        service.offer(T0.plusSeconds(1), calc(), AlertLevel.WARNING);
        service.offer(T0.plusSeconds(1), calc(), AlertLevel.WARNING);

        LineMarginService restarted = direct(repository); // 같은 저장소, 같은 칸
        restarted.offer(T0.plusSeconds(3), calc(), AlertLevel.CRITICAL);

        assertThat(repository.rows()).hasSize(1);
        assertThat(repository.rows().getFirst().level()).isEqualTo(AlertLevel.WARNING); // 처음 값
    }

    @Test
    void 계산할_수_없으면_저장하지_않고_그_칸의_다음_판정에서_저장한다() {
        service = direct(repository);

        service.offer(T0, null, null); // BF 상태 모름 등
        service.offer(T0.plusSeconds(1), calc(), null);

        assertThat(repository.rows()).extracting(LineMarginSample::at).containsExactly(T0);
    }

    @Test
    void DB가_막혀도_offer는_바로_돌아오고_풀리면_저장된다() throws InterruptedException {
        CountDownLatch release = new CountDownLatch(1);
        service = LineMarginService.create(blocking(release), 10);

        long started = System.nanoTime();
        service.offer(T0, calc(), null);
        service.offer(T0.plusSeconds(5), calc(), null);
        service.offer(T0.plusSeconds(10), calc(), null);
        Duration took = Duration.ofNanos(System.nanoTime() - started);
        release.countDown();

        assertThat(took).isLessThan(Duration.ofMillis(500)); // 저장 1건이 끝나기를 기다리지 않는다
        assertThat(eventually(() -> repository.rows().size() == 3)).isTrue();
    }

    @Test
    void 대기열이_차면_버리고_예외_없이_계속한다() throws InterruptedException {
        CountDownLatch release = new CountDownLatch(1);
        service = LineMarginService.create(blocking(release), 1); // 저장 중 1건 + 대기 1건

        assertThatCode(() -> {
            for (int i = 0; i < 5; i++) {
                service.offer(T0.plusSeconds(5L * i), calc(), null);
            }
        }).doesNotThrowAnyException();
        release.countDown();

        assertThat(eventually(() -> repository.rows().size() == 2)).isTrue();
        Thread.sleep(200); // 버린 것이 뒤늦게 저장되지 않는지
        assertThat(repository.rows()).hasSize(2);
    }

    @Test
    void 저장이_실패해도_다음_칸은_저장한다() throws InterruptedException {
        AtomicInteger calls = new AtomicInteger();
        List<LineMarginSample> saved = new CopyOnWriteArrayList<>();
        LineMarginRepository flaky = new LineMarginRepository() {
            @Override
            public void insert(LineMarginSample sample) {
                if (calls.incrementAndGet() == 1) {
                    throw new IllegalStateException("DB 끊김");
                }
                saved.add(sample);
            }

            @Override
            public List<LineMarginSample> findBetween(Instant from, Instant to) {
                return List.of();
            }
        };
        service = LineMarginService.create(flaky, 10);

        service.offer(T0, calc(), null);
        service.offer(T0.plusSeconds(5), calc(), null);

        assertThat(eventually(() -> saved.size() == 1)).isTrue();
        assertThat(saved.getFirst().at()).isEqualTo(T0.plusSeconds(5));
    }

    /** release가 열릴 때까지 insert가 멈추는 저장소 (느린 DB) */
    private LineMarginRepository blocking(CountDownLatch release) {
        return new LineMarginRepository() {
            @Override
            public void insert(LineMarginSample sample) {
                try {
                    release.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                repository.insert(sample);
            }

            @Override
            public List<LineMarginSample> findBetween(Instant from, Instant to) {
                return repository.findBetween(from, to);
            }
        };
    }

    private static boolean eventually(java.util.function.BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return true;
            }
            Thread.sleep(20);
        }
        return condition.getAsBoolean();
    }
}
