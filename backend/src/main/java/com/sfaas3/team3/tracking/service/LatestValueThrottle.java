package com.sfaas3.team3.tracking.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 키마다 minInterval에 한 번까지만 내보내고, 그 사이에 온 값은 마지막 것만 남긴다(최신값 덮어쓰기) (decision D-051).
 * AGV 위치를 AGV마다 초당 2번까지만 보내는 데 쓴다(계약 §4, AGENTS.md §8).
 *
 * - offer(): 마지막으로 보낸 지 minInterval이 지났으면 바로 내보낼 값을 돌려준다. 아니면 맡아 둔다.
 * - flushDue(): 타이머가 짧은 간격으로 부른다. 맡아 둔 값 중 보낼 차례가 된 것을 돌려준다.
 * 맡아 둔 마지막 값은 버리지 않으므로, 멈춘 AGV의 마지막 위치도 결국 화면에 간다.
 *
 * 시간은 Clock으로 받아 테스트에서 움직인다. offer와 flushDue가 다른 스레드에서 불리므로 synchronized.
 */
public class LatestValueThrottle<T> {

    private final Clock clock;
    private final Duration minInterval;
    // synchronized로 감싸지만, 싱글톤 빈의 공유 상태라 규칙대로 ConcurrentHashMap (AGENTS.md §5)
    private final Map<String, Instant> lastSent = new ConcurrentHashMap<>();
    private final Map<String, T> pending = new ConcurrentHashMap<>();

    public LatestValueThrottle(Clock clock, Duration minInterval) {
        this.clock = clock;
        this.minInterval = minInterval;
    }

    /** @return 지금 내보낼 값. 비어 있으면 맡아 두었다(전에 맡은 값은 이 값으로 덮어씀) */
    public synchronized Optional<T> offer(String key, T value) {
        Instant now = clock.instant();
        if (due(key, now)) {
            lastSent.put(key, now);
            pending.remove(key); // 더 새 값을 지금 보내므로 맡아 둔 옛 값은 필요 없다
            return Optional.of(value);
        }
        pending.put(key, value);
        return Optional.empty();
    }

    /** @return 맡아 둔 값 중 보낼 차례가 된 것들 */
    public synchronized List<T> flushDue() {
        Instant now = clock.instant();
        List<T> ready = new ArrayList<>();
        Iterator<Map.Entry<String, T>> it = pending.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, T> entry = it.next();
            if (due(entry.getKey(), now)) {
                lastSent.put(entry.getKey(), now);
                ready.add(entry.getValue());
                it.remove();
            }
        }
        return ready;
    }

    /** 처음이거나, 마지막으로 보낸 지 minInterval 이상 지났다 */
    private boolean due(String key, Instant now) {
        Instant last = lastSent.get(key);
        return last == null || !now.isBefore(last.plus(minInterval));
    }
}
