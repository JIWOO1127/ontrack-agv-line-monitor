package com.sfaas3.team3.fms.journal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sfaas3.team3.fms.TestWorld.MutableClock;
import com.sfaas3.team3.fms.journal.adapter.JournalingMessageBus;
import com.sfaas3.team3.fms.journal.domain.FmsJournal.Entry;
import com.sfaas3.team3.fms.mqtt.InMemoryMessageBus;
import com.sfaas3.team3.fms.mqtt.Topics;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** T3-73: fms/task·fms/assignment 만 journal 에 먼저 남기고 발행한다. journal 이 죽어도 발행은 계속. */
class JournalingMessageBusTest {
    static final Instant T0 = Instant.parse("2026-11-19T01:00:00Z");
    MutableClock clock;
    InMemoryMessageBus inner;
    InMemoryJournal journal;
    JournalingMessageBus bus;

    @BeforeEach
    void setUp() {
        clock = new MutableClock(T0);
        inner = new InMemoryMessageBus();
        journal = new InMemoryJournal();
        bus = new JournalingMessageBus(inner, journal, clock);
    }

    @Test
    void taskAndAssignmentAreJournaledOnceEachAndPublished() {
        bus.publish(Topics.FMS_TASK, "{\"t\":1}");
        clock.advance(Duration.ofSeconds(1));
        bus.publish(Topics.FMS_ASSIGNMENT, "{\"a\":1}");

        assertEquals(List.of(new Entry(Topics.FMS_TASK, "{\"t\":1}", T0),
                new Entry(Topics.FMS_ASSIGNMENT, "{\"a\":1}", T0.plusSeconds(1))), journal.all());
        assertEquals(List.of("{\"t\":1}"), inner.publishedTo(Topics.FMS_TASK));
        assertEquals(List.of("{\"a\":1}"), inner.publishedTo(Topics.FMS_ASSIGNMENT));
    }

    @Test
    void otherTopicsAreNotJournaled() {
        bus.publish(Topics.agvOrder("AGV-B01"), "{\"order\":1}");
        bus.publish(Topics.agvInstantActions("AGV-B01"), "{}");
        bus.publish(Topics.FMS_REASSIGN_RESULT, "{}");
        assertTrue(journal.all().isEmpty());
        assertEquals(3, inner.published().size(), "발행은 그대로");
    }

    @Test
    void journalFailureStillPublishesAndCountsTheFailure() {
        journal.failNext = true;
        bus.publish(Topics.FMS_TASK, "{\"t\":1}");
        assertEquals(List.of("{\"t\":1}"), inner.publishedTo(Topics.FMS_TASK), "Redis 때문에 배차가 멈추면 안 된다");
        assertEquals(1, bus.appendFailures());
        bus.publish(Topics.FMS_TASK, "{\"t\":2}");
        assertEquals(1, journal.all().size(), "다음 것은 다시 남긴다");
        assertEquals(1, bus.appendFailures());
    }

    @Test
    void subscribeGoesToTheInnerBus() {
        List<String> got = new ArrayList<>();
        bus.subscribe("x/#", (t, p) -> got.add(p));
        inner.publish("x/y", "hi");
        assertEquals(List.of("hi"), got);
    }

    @Test
    void trimRemovesEntriesOlderThanTheCutoff() {
        bus.publish(Topics.FMS_TASK, "old");
        clock.advance(Duration.ofHours(25));
        bus.publish(Topics.FMS_TASK, "new");
        journal.trim(clock.instant().minus(Duration.ofHours(24)));
        assertEquals(List.of("new"), journal.all().stream().map(Entry::payload).toList());
    }
}
