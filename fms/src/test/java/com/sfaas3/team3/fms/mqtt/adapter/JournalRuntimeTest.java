package com.sfaas3.team3.fms.mqtt.adapter;

import static com.sfaas3.team3.fms.mqtt.BrokerSupport.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sfaas3.team3.fms.journal.InMemoryJournal;
import com.sfaas3.team3.fms.journal.adapter.ResyncResponder;
import com.sfaas3.team3.fms.journal.domain.FmsJournal.Entry;
import com.sfaas3.team3.fms.mqtt.BrokerSupport;
import com.sfaas3.team3.fms.mqtt.Topics;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** T3-73: 실제 조립(FmsRuntime)에서 fms/task 가 journal 에 남고, resync-request 로 원래 토픽에 다시 나온다. */
class JournalRuntimeTest {
    static final Path MASTER = Path.of("..", "docs", "design", "master-data");
    static BrokerSupport broker;

    @BeforeAll
    static void start() throws Exception {
        broker = BrokerSupport.start();
    }

    @AfterAll
    static void stop() {
        broker.stop();
    }

    @Test
    void planTasksAreJournaledAndReplayedOnResyncRequest() throws Exception {
        String run = Long.toString(System.nanoTime(), 36);
        InMemoryJournal journal = new InMemoryJournal();
        FmsRuntime fms = new FmsRuntime(new FmsRuntime.Config(broker.url(), "fms-jr-" + run, MASTER,
                Duration.ofMillis(100), 3), Clock.systemUTC(), journal, Duration.ofHours(24));
        PahoMessageBus peer = new PahoMessageBus(PahoMessageBus.Config.of(broker.url(), "peer-jr-" + run));
        try {
            List<String> tasks = new CopyOnWriteArrayList<>();
            peer.subscribe(Topics.FMS_TASK, (t, p) -> tasks.add(p));
            peer.connect();
            fms.start();

            peer.publish(Topics.PLAN_RELEASED, "{\"msg_id\":\"" + UUID.randomUUID()
                    + "\",\"ts\":\"2026-11-19T10:00:00+09:00\",\"plan_id\":\"PLAN-JR\",\"version\":1,"
                    + "\"items\":[{\"seq\":1,\"spec\":\"CARGO\",\"qty\":1,\"planned_start\":null,\"priority\":0}]}");
            assertTrue(await(() -> tasks.size() >= 2, 5000), "계획이 fms/task 로 나온다");
            assertTrue(await(() -> journal.all().size() >= 2, 2000), "보낸 fms/task 가 journal 에 남는다");
            assertTrue(journal.all().stream().allMatch(e -> e.topic().equals(Topics.FMS_TASK)));
            int before = tasks.size();

            peer.publish(ResyncResponder.TOPIC, "{\"msg_id\":\"" + UUID.randomUUID()
                    + "\",\"ts\":\"2026-11-19T10:05:00+09:00\",\"since\":null}");
            assertTrue(await(() -> tasks.size() >= before * 2, 5000), "보관분이 원래 토픽으로 다시 나온다");
            assertEquals(journal.all().stream().map(Entry::payload).toList(), tasks.subList(before, before * 2),
                    "원래 payload 그대로, 같은 순서");
            assertEquals(before, journal.all().size(), "다시 보낸 것은 journal 에 또 쌓이지 않는다");
            assertEquals(before, fms.resync().replayed());
            assertEquals(0, fms.bus().handlerErrors());
        } finally {
            peer.close();
            fms.stop();
        }
    }

    @Test
    void trimRemovesEntriesOlderThanTheRetention() throws Exception {
        InMemoryJournal journal = new InMemoryJournal();
        Instant now = Instant.parse("2026-11-19T01:00:00Z");
        FmsRuntime fms = new FmsRuntime(new FmsRuntime.Config(broker.url(), "fms-trim", MASTER,
                Duration.ofMillis(100), 1), Clock.fixed(now, java.time.ZoneOffset.UTC), journal, Duration.ofHours(24));
        journal.append(Topics.FMS_TASK, "old", now.minus(Duration.ofHours(25)));
        journal.append(Topics.FMS_TASK, "new", now.minus(Duration.ofHours(1)));
        fms.trimJournal();
        assertEquals(List.of("new"), journal.all().stream().map(Entry::payload).toList());
    }
}
