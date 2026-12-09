package com.sfaas3.team3.tracking.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import com.sfaas3.team3.tracking.domain.EquipState;
import com.sfaas3.team3.tracking.domain.EquipmentEvent;
import com.sfaas3.team3.tracking.domain.LineCondition;
import com.sfaas3.team3.tracking.domain.LineState;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** #22 (계획 PR2 2-b): 바뀜 표시와 이력 큐. 서비스 잠금 없이 이 클래스만 본다. */
class StateChangeBufferTest {

    private static final Instant T0 = Instant.parse("2026-12-09T01:00:00Z");

    @Test
    void 이력이_상한을_넘으면_오래된_것부터_버리고_수를_센다() {
        StateChangeBuffer buffer = new StateChangeBuffer(3);
        for (int i = 1; i <= 5; i++) {
            buffer.addEvent(event(i));
        }

        StateBatch batch = drain(buffer);

        assertThat(batch.events()).extracting(EquipmentEvent::at)
                .containsExactly(T0.plusSeconds(3), T0.plusSeconds(4), T0.plusSeconds(5));
        assertThat(buffer.eventsDropped()).isEqualTo(2);
    }

    /** 다시 넣은 이력은 새 이력보다 오래됐다. 상한을 넘으면 다시 넣은 것부터 버린다 */
    @Test
    void 다시_넣어서_상한을_넘어도_오래된_것부터_버린다() {
        StateChangeBuffer buffer = new StateChangeBuffer(3);
        buffer.addEvent(event(1));
        buffer.addEvent(event(2));
        StateBatch failed = drain(buffer);
        buffer.addEvent(event(3));
        buffer.addEvent(event(4));

        buffer.requeue(failed); // 1, 2 를 앞으로 → 1 2 3 4 → 상한 3 → 1 버림

        assertThat(drain(buffer).events()).extracting(EquipmentEvent::at)
                .containsExactly(T0.plusSeconds(2), T0.plusSeconds(3), T0.plusSeconds(4));
        assertThat(buffer.eventsDropped()).isEqualTo(1);
    }

    /**
     * 쓰는 쪽: 메모리에 넣고 → 표시. 꺼내는 쪽: 표시 지우기 → 메모리 읽기 (D31).
     * 이 순서면 꺼내기가 언제 끼어들어도, 마지막에 한 번 더 꺼냈을 때 모든 키의 마지막 꺼낸 값 = 메모리 값이다.
     */
    @Test
    @Timeout(30)
    void 여러_스레드가_넣는_동안_꺼내도_놓치는_키가_없다() throws Exception {
        StateChangeBuffer buffer = new StateChangeBuffer();
        Map<String, LineState> memory = new ConcurrentHashMap<>();
        int writers = 4;
        int keysPerWriter = 50;
        int writesPerWriter = 20_000;
        ExecutorService pool = Executors.newFixedThreadPool(writers + 1);
        CountDownLatch start = new CountDownLatch(1);
        AtomicBoolean writing = new AtomicBoolean(true);
        Map<String, LineState> lastDrained = new HashMap<>(); // 꺼내는 스레드 하나만 쓰고, join 뒤에 읽는다

        Future<?> drainer = pool.submit(() -> {
            start.await();
            while (writing.get()) {
                collect(drain(buffer, memory), lastDrained);
            }
            return null;
        });
        List<Future<?>> writerTasks = new ArrayList<>();
        for (int w = 0; w < writers; w++) {
            int writer = w;
            writerTasks.add(pool.submit(() -> {
                start.await();
                for (int n = 0; n < writesPerWriter; n++) {
                    String key = "W" + writer + "-" + (n % keysPerWriter); // 키마다 쓰는 스레드는 하나
                    memory.put(key, line(key, n)); // ① 메모리
                    buffer.markLine(key, T0);       // ② 표시
                }
                return null;
            }));
        }
        start.countDown();
        for (Future<?> task : writerTasks) {
            task.get(20, TimeUnit.SECONDS);
        }
        writing.set(false);
        drainer.get(20, TimeUnit.SECONDS);
        pool.shutdown();

        collect(drain(buffer, memory), lastDrained); // 종료 저장처럼 마지막 한 번

        assertThat(memory).hasSize(writers * keysPerWriter);
        assertThat(lastDrained).isEqualTo(memory);
    }

    /**
     * 위 여러 스레드 테스트는 틈이 좁아 순서를 잘못 짜도 대개 통과한다(순서를 뒤집어 6번 돌려 1번만 실패, 확인함).
     * 그래서 가장 위험한 순간을 일부러 만든다: 꺼내는 쪽이 메모리를 읽은 바로 뒤에 새 값이 들어와 표시된다.
     * 표시를 먼저 지웠다면 새 표시가 남아 다음 꺼내기에 새 값이 나온다. 읽고 나서 지우면 새 표시까지 지워 놓친다.
     */
    @Test
    void 메모리를_읽은_직후_새_값이_들어와도_다음_꺼내기에_나온다() {
        StateChangeBuffer buffer = new StateChangeBuffer();
        Map<String, LineState> memory = new ConcurrentHashMap<>();
        memory.put("BF", line("BF", 1));
        buffer.markLine("BF", T0);
        AtomicBoolean interleaved = new AtomicBoolean();

        StateBatch first = buffer.drain(id -> Optional.empty(), id -> {
            LineState read = memory.get(id);
            if (interleaved.compareAndSet(false, true)) { // 읽은 직후 다른 스레드가 쓴 것처럼
                memory.put(id, line(id, 2));
                buffer.markLine(id, T0.plusSeconds(1));
            }
            return Optional.of(read);
        }, id -> Optional.empty());
        StateBatch second = drain(buffer, memory);

        assertThat(first.lines()).extracting(m -> m.value().occupied()).containsExactly(1);
        assertThat(second.lines()).extracting(m -> m.value().occupied(), StateBatch.Marked::markedAt)
                .containsExactly(tuple(2, T0.plusSeconds(1)));
    }

    private static void collect(StateBatch batch, Map<String, LineState> lastDrained) {
        batch.lines().forEach(m -> lastDrained.put(m.value().zoneId(), m.value()));
    }

    private static StateBatch drain(StateChangeBuffer buffer) {
        return buffer.drain(id -> Optional.empty(), id -> Optional.empty(), id -> Optional.empty());
    }

    private static StateBatch drain(StateChangeBuffer buffer, Map<String, LineState> memory) {
        return buffer.drain(id -> Optional.empty(), id -> Optional.ofNullable(memory.get(id)), id -> Optional.empty());
    }

    private static EquipmentEvent event(int second) {
        return new EquipmentEvent("S2-EQ1", EquipState.RUN, EquipState.IDLE, T0.plusSeconds(second), null);
    }

    private static LineState line(String zoneId, int occupied) {
        return new LineState(zoneId, LineCondition.RUN, occupied, Integer.MAX_VALUE, null, T0, T0);
    }
}
