package com.sfaas3.team3.tracking.repository;

import com.sfaas3.team3.tracking.service.DuplicateFilter;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 중복 확인의 메모리 구현. 키마다 "언제까지 기억하는지"를 둔다 (decision D-049).
 * 재시작하면 비워진다. 차량 이벤트는 복구할 때 DB의 msg_id로 다시 채운다 (decision D-044).
 */
public class InMemoryDuplicateFilter implements DuplicateFilter {

    /** 이 횟수마다 기억이 끝난 키를 지운다. 매번 지우면 느리고, 안 지우면 메모리가 계속 는다 */
    static final int CLEANUP_EVERY = 10_000;

    private final Clock clock;
    private final Map<String, Instant> expiresAt = new ConcurrentHashMap<>();
    private final AtomicLong calls = new AtomicLong();

    public InMemoryDuplicateFilter(Clock clock) {
        this.clock = clock;
    }

    @Override
    public boolean firstTime(String key, Duration ttl) {
        Instant now = clock.instant();
        AtomicBoolean first = new AtomicBoolean(false);
        // compute는 같은 키에 대해 한 스레드씩만 돈다. 그래서 동시에 불려도 true는 한 번만 나온다
        expiresAt.compute(key, (k, until) -> {
            if (until != null && now.isBefore(until)) {
                return until; // 기억 중: 그대로 두고 false
            }
            first.set(true);
            return now.plus(ttl);
        });
        if (calls.incrementAndGet() % CLEANUP_EVERY == 0) {
            expiresAt.values().removeIf(until -> !now.isBefore(until));
        }
        return first.get();
    }

    /** 기억 중인 키 수 (지우기 전의 끝난 키 포함). 테스트용 */
    int size() {
        return expiresAt.size();
    }
}
