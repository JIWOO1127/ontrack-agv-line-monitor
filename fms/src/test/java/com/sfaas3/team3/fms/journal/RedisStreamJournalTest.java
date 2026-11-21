package com.sfaas3.team3.fms.journal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.sfaas3.team3.fms.TestWorld.MutableClock;
import com.sfaas3.team3.fms.journal.adapter.JournalingMessageBus;
import com.sfaas3.team3.fms.journal.adapter.RedisStreamJournal;
import com.sfaas3.team3.fms.journal.domain.FmsJournal.Entry;
import com.sfaas3.team3.fms.mqtt.InMemoryMessageBus;
import com.sfaas3.team3.fms.mqtt.Topics;
import io.lettuce.core.RedisURI;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * T3-73 Redis 보관소. Redis 가 없을 때의 동작은 늘 시험한다. 실제 Redis 시험은 FMS_REDIS_URL 이 있을 때만 돈다
 * (CI 는 건너뜀, 새 테스트 의존성 없음). 예: FMS_REDIS_URL=redis://localhost:6379/15
 * 이 시험은 키 fms:journal 을 모두 지우므로 시험 전용 DB 번호를 쓴다. DB 0(FMS 가 쓰는 기본값)이면 건너뛴다.
 */
class RedisStreamJournalTest {

    @Test
    void unreachableRedisFailsFastAndPublishingContinues() {
        try (RedisStreamJournal journal = new RedisStreamJournal("redis://127.0.0.1:1")) { // 아무도 없는 포트
            InMemoryMessageBus inner = new InMemoryMessageBus();
            JournalingMessageBus bus = new JournalingMessageBus(inner, journal,
                    new MutableClock(Instant.parse("2026-11-19T01:00:00Z")));
            long start = System.nanoTime();
            bus.publish(Topics.FMS_TASK, "t1");
            long ms = Duration.ofNanos(System.nanoTime() - start).toMillis();
            assertEquals(List.of("t1"), inner.publishedTo(Topics.FMS_TASK), "Redis 가 없어도 발행은 된다");
            assertEquals(1, bus.appendFailures());
            assertTrue(ms < 5_000, "오래 막히지 않는다: " + ms + "ms");
            assertThrows(RuntimeException.class, () -> journal.since(null));
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "FMS_REDIS_URL", matches = ".+")
    void appendSinceAndTrimOnARealRedis() {
        String url = System.getenv("FMS_REDIS_URL");
        // 운영·시연 Redis(DB 0)의 배차 기록을 지우지 않게 막는다
        assumeTrue(RedisURI.create(url).getDatabase() != 0, "DB 0 은 건너뜀. 예: redis://localhost:6379/15");
        try (RedisStreamJournal journal = new RedisStreamJournal(url)) {
            Instant now = Instant.now();
            journal.trim(now.plusSeconds(3600)); // 전에 남은 것을 비운다(시험 전용 Redis 를 쓴다)
            journal.append(Topics.FMS_TASK, "t1", now.minusSeconds(20));
            journal.append(Topics.FMS_ASSIGNMENT, "a1", now.minusSeconds(10));
            journal.append(Topics.FMS_TASK, "t2", now);

            assertEquals(List.of("t1", "a1", "t2"), journal.since(null).stream().map(Entry::payload).toList());
            List<Entry> fromA1 = journal.since(now.minusSeconds(10));
            assertEquals(List.of(new Entry(Topics.FMS_ASSIGNMENT, "a1", Instant.ofEpochMilli(
                    now.minusSeconds(10).toEpochMilli())), new Entry(Topics.FMS_TASK, "t2",
                    Instant.ofEpochMilli(now.toEpochMilli()))), fromA1, "같은 시각 포함, 원래 토픽 그대로");

            journal.trim(Instant.now().plusSeconds(1)); // Stream ID(Redis 시계) 기준으로 지금까지 모두 지난 것
            assertTrue(journal.since(null).isEmpty());
        }
    }
}
