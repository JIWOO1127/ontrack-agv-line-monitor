package com.sfaas3.team3.fms.journal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sfaas3.team3.fms.TestWorld.MutableClock;
import com.sfaas3.team3.fms.journal.adapter.JournalingMessageBus;
import com.sfaas3.team3.fms.journal.adapter.ResyncResponder;
import com.sfaas3.team3.fms.journal.domain.FmsJournal;
import com.sfaas3.team3.fms.mqtt.InMemoryMessageBus;
import com.sfaas3.team3.fms.mqtt.Topics;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * T3-73: OnTrack 이 켜지며 보낸 resync-request 의 since 이후 기록을 원래 토픽·payload 그대로, 오래된 순으로 다시 보낸다.
 * 같은 msg_id 는 한 번만. 형식이 틀리면 무시하고 센다. 다시 보낸 것은 journal 에 또 쌓이지 않는다.
 */
class ResyncResponderTest {
    static final Instant T0 = Instant.parse("2026-11-19T01:00:00Z"); // KST 10:00
    MutableClock clock;
    InMemoryMessageBus raw;
    InMemoryJournal journal;
    JournalingMessageBus journaling;
    ResyncResponder resync;
    int base; // 준비 단계에서 발행한 수(그 뒤만 본다)

    @BeforeEach
    void setUp() {
        clock = new MutableClock(T0);
        raw = new InMemoryMessageBus();
        journal = new InMemoryJournal();
        journaling = new JournalingMessageBus(raw, journal, clock);
        resync = new ResyncResponder(raw, journal);
        resync.start();
        // 10:00:00 task-1, 10:00:10 assignment-1, 10:00:20 task-2
        journaling.publish(Topics.FMS_TASK, "task-1");
        clock.advance(Duration.ofSeconds(10));
        journaling.publish(Topics.FMS_ASSIGNMENT, "assignment-1");
        clock.advance(Duration.ofSeconds(10));
        journaling.publish(Topics.FMS_TASK, "task-2");
        base = raw.published().size();
    }

    static String request(String msgId, String since) {
        return "{\"msg_id\":\"" + msgId + "\",\"ts\":\"2026-11-19T10:05:00+09:00\",\"since\":"
                + (since == null ? "null" : "\"" + since + "\"") + "}";
    }

    List<String> resent() {
        List<String[]> all = raw.published();
        return all.subList(base, all.size()).stream().map(p -> p[0] + " " + p[1]).toList();
    }

    @Test
    void replaysOnlyEntriesFromSinceInOrderOnTheirOriginalTopics() {
        raw.publish(ResyncResponder.TOPIC, request("r1", "2026-11-19T10:00:10+09:00"));
        assertEquals(List.of(ResyncResponder.TOPIC + " " + request("r1", "2026-11-19T10:00:10+09:00"),
                Topics.FMS_ASSIGNMENT + " assignment-1", Topics.FMS_TASK + " task-2"), resent(),
                "since 와 같은 시각(10:00:10)도 보낸다. 앞의 task-1 은 보내지 않는다");
        assertEquals(2, resync.replayed());
    }

    @Test
    void nullSinceReplaysEverythingKept() {
        raw.publish(ResyncResponder.TOPIC, request("r1", null));
        assertEquals(List.of(Topics.FMS_TASK + " task-1", Topics.FMS_ASSIGNMENT + " assignment-1",
                Topics.FMS_TASK + " task-2"), resent().subList(1, resent().size()));
    }

    @Test
    void sameMsgIdIsHandledOnce() {
        raw.publish(ResyncResponder.TOPIC, request("r1", null));
        raw.publish(ResyncResponder.TOPIC, request("r1", null));
        assertEquals(3, resync.replayed());
        assertEquals(1, resync.duplicates());
        raw.publish(ResyncResponder.TOPIC, request("r2", null));
        assertEquals(6, resync.replayed(), "새 msg_id 는 다시 보낸다");
    }

    @Test
    void malformedRequestsAreIgnoredAndCounted() {
        for (String bad : List.of("not json", "[]", "{\"ts\":\"2026-11-19T10:05:00+09:00\",\"since\":null}",
                request("r1", "어제"), "{\"msg_id\":\"r2\",\"ts\":\"x\",\"since\":null}")) {
            raw.publish(ResyncResponder.TOPIC, bad);
        }
        assertEquals(5, resync.malformed());
        assertEquals(0, resync.replayed());
    }

    @Test
    void replayedMessagesAreNotJournaledAgain() {
        raw.publish(ResyncResponder.TOPIC, request("r1", null));
        assertEquals(3, journal.all().size());
    }

    @Test
    void journalReadFailureDoesNotThrowAndTheSameRequestCanBeRetried() {
        FmsJournal broken = new FmsJournal() {
            boolean down = true;

            @Override
            public void append(String topic, String payload, Instant ts) { }

            @Override
            public List<Entry> since(Instant since) {
                if (down) {
                    down = false;
                    throw new IllegalStateException("redis down");
                }
                return List.of(new Entry(Topics.FMS_TASK, "late", T0));
            }

            @Override
            public void trim(Instant before) { }
        };
        InMemoryMessageBus bus2 = new InMemoryMessageBus();
        ResyncResponder r = new ResyncResponder(bus2, broken);
        r.start();
        bus2.publish(ResyncResponder.TOPIC, request("r1", null));
        assertEquals(1, r.failures());
        assertTrue(bus2.publishedTo(Topics.FMS_TASK).isEmpty());
        bus2.publish(ResyncResponder.TOPIC, request("r1", null)); // QoS 1 재전달: 실패한 요청은 다시 받는다
        assertEquals(List.of("late"), bus2.publishedTo(Topics.FMS_TASK));
    }
}
