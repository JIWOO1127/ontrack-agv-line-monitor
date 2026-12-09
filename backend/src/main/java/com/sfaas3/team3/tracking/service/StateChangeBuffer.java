package com.sfaas3.team3.tracking.service;

import com.sfaas3.team3.tracking.domain.AgvStatus;
import com.sfaas3.team3.tracking.domain.EquipmentEvent;
import com.sfaas3.team3.tracking.domain.EquipmentState;
import com.sfaas3.team3.tracking.domain.LineState;
import com.sfaas3.team3.tracking.service.StateBatch.Marked;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;

/**
 * batch 모드의 바뀜 표시와 설비 상태 변화 이력 (#1 계획 PR2, D30·D31·D7).
 *
 * <p>표시에는 <b>키와 처음 표시 시각만</b> 담는다. 값은 꺼낼 때 메모리(CurrentStateStore)에서 읽는다.
 * 그래서 옛 값을 들고 있는 곳이 없고, 저장이 실패해 다시 넣어도 옛 값이 끼지 않는다.
 *
 * <p>순서 약속 (D31). 쓰는 쪽: 메모리 반영 → 표시 → 이력. 꺼내는 쪽: 이력 꺼내기 → 키마다 표시 지우기 → 메모리 읽기.
 * 지운 뒤 새 값이 오면 다시 표시되어 다음 꺼내기에 나온다(두 번 써도 결과는 같다). 지금은 둘 다 서비스 잠금 안에서
 * 부르지만, 잠금이 없어도 키를 놓치지 않게 이 순서를 지킨다(테스트로 확인).
 */
public class StateChangeBuffer {

    /** 이력 큐 상한 기본값 (D7). 설정 연결(state-flush-event-queue-max)은 2-d */
    public static final int DEFAULT_EVENT_QUEUE_MAX = 10_000;

    // 표마다 키 → 처음 표시 시각. 여러 스레드가 같이 쓰므로 ConcurrentHashMap (AGENTS §5)
    private final Map<String, Instant> equipments = new ConcurrentHashMap<>();
    private final Map<String, Instant> lines = new ConcurrentHashMap<>();
    private final Map<String, Instant> agvs = new ConcurrentHashMap<>();
    // 이력은 합치지 않고 쌓는다(D30). 다시 넣을 때 앞으로 넣어야 해서 Deque. size() 는 전체를 세므로 길이는 따로 센다
    private final ConcurrentLinkedDeque<EquipmentEvent> events = new ConcurrentLinkedDeque<>();
    private final AtomicInteger eventCount = new AtomicInteger();
    private final AtomicLong eventsDropped = new AtomicLong();
    // 이력의 넣기·버리기·꺼내기를 한 덩어리로: 둘이 동시에 상한을 맞추다 하나 더 버리는 일을 막는다. 이력은 초당 몇 건이라 가볍다
    private final Object eventLock = new Object();
    private final int eventQueueMax;

    public StateChangeBuffer() {
        this(DEFAULT_EVENT_QUEUE_MAX);
    }

    /** @param eventQueueMax 이력 큐 상한. 넘으면 가장 오래된 것부터 버린다 */
    public StateChangeBuffer(int eventQueueMax) {
        if (eventQueueMax < 1) {
            throw new IllegalArgumentException("이력 큐 상한은 1 이상이어야 한다: " + eventQueueMax);
        }
        this.eventQueueMax = eventQueueMax;
    }

    /** 이미 표시돼 있으면 처음 시각을 그대로 둔다 (putIfAbsent) */
    public void markEquipment(String equipId, Instant at) {
        equipments.putIfAbsent(equipId, at);
    }

    public void markLine(String zoneId, Instant at) {
        lines.putIfAbsent(zoneId, at);
    }

    public void markAgv(String agvId, Instant at) {
        agvs.putIfAbsent(agvId, at);
    }

    /** 이력 1건을 뒤에 넣는다. 상한을 넘으면 가장 오래된 것부터 버리고 센다 (D7) */
    public void addEvent(EquipmentEvent event) {
        synchronized (eventLock) {
            events.addLast(event);
            eventCount.incrementAndGet();
            dropOverflow();
        }
    }

    /**
     * 지금까지 표시된 것을 꺼낸다. 꺼낸 키의 표시는 지워진다.
     *
     * @param equipment 설비 키 → 메모리의 지금 값. 없으면(있을 수 없지만) 그 키는 건너뛴다. line, agv 도 같다
     */
    public StateBatch drain(Function<String, Optional<EquipmentState>> equipment,
                            Function<String, Optional<LineState>> line,
                            Function<String, Optional<AgvStatus>> agv) {
        List<EquipmentEvent> drainedEvents = drainEvents(); // ① 이력 먼저: 꺼낸 이력의 상태(또는 더 새 상태)가 같은 묶음에 들어간다
        return new StateBatch(
                drainKeys(equipments, equipment),
                drainKeys(lines, line),
                drainKeys(agvs, agv),
                drainedEvents);
    }

    /**
     * 저장에 실패한 묶음을 되돌린다 (D35). 키는 처음 표시 시각을 지킨다: 그 사이 다시 표시됐으면 둘 중 이른 시각.
     * 값은 넣지 않는다(꺼낼 때 메모리의 최신 값을 읽는다). 이력은 원래 순서대로 큐 앞으로 넣는다.
     */
    public void requeue(StateBatch batch) {
        batch.equipments().forEach(m -> remark(equipments, m.value().equipId(), m.markedAt()));
        batch.lines().forEach(m -> remark(lines, m.value().zoneId(), m.markedAt()));
        batch.agvs().forEach(m -> remark(agvs, m.value().agvId(), m.markedAt()));
        synchronized (eventLock) {
            List<EquipmentEvent> back = batch.events();
            for (int i = back.size() - 1; i >= 0; i--) { // 뒤에서부터 앞으로 넣어야 원래 순서가 된다
                events.addFirst(back.get(i));
            }
            eventCount.addAndGet(back.size());
            dropOverflow(); // 다시 넣은 것이 가장 오래됐으므로 그것부터 버린다
        }
    }

    /** 상한을 넘어 버린 이력 수(누적). 요약 로그 flush_events_dropped 는 2-d 에서 잇는다 */
    public long eventsDropped() {
        return eventsDropped.get();
    }

    /** 아직 꺼내지 않은 바뀜 표시 수(세 표 합, 지금 값). 요약 로그 flush_pending (2-c) */
    public int pendingKeys() {
        return equipments.size() + lines.size() + agvs.size();
    }

    /** 아직 꺼내지 않은 이력 수(지금 값). 요약 로그 flush_pending_events (2-c) */
    public int pendingEvents() {
        return eventCount.get();
    }

    /** eventLock 안에서 부른다 */
    private void dropOverflow() {
        while (eventCount.get() > eventQueueMax && events.pollFirst() != null) {
            eventCount.decrementAndGet();
            eventsDropped.incrementAndGet();
        }
    }

    private List<EquipmentEvent> drainEvents() {
        synchronized (eventLock) {
            List<EquipmentEvent> drained = new ArrayList<>();
            EquipmentEvent e;
            while ((e = events.pollFirst()) != null) {
                drained.add(e);
            }
            eventCount.addAndGet(-drained.size());
            return drained;
        }
    }

    /** 키마다 ② 표시를 먼저 지우고 ③ 그 뒤 메모리를 읽는다. 반대로 하면 읽은 뒤 들어온 새 값의 표시까지 지워 놓친다 */
    private static <T> List<Marked<T>> drainKeys(Map<String, Instant> marks, Function<String, Optional<T>> current) {
        List<Marked<T>> rows = new ArrayList<>();
        for (String key : marks.keySet()) { // ConcurrentHashMap: 도는 중에 지우거나 넣어도 된다
            Instant markedAt = marks.remove(key);
            if (markedAt == null) {
                continue;
            }
            current.apply(key).ifPresent(value -> rows.add(new Marked<>(value, markedAt)));
        }
        return rows;
    }

    private static void remark(Map<String, Instant> marks, String key, Instant markedAt) {
        marks.merge(key, markedAt, (now, back) -> now.isBefore(back) ? now : back); // 이른 시각을 남긴다
    }
}
