package com.sfaas3.team3.fms.mqtt.adapter;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;

import com.sfaas3.team3.fms.journal.adapter.RedisStreamJournal;
import com.sfaas3.team3.fms.journal.domain.FmsJournal;
import org.junit.jupiter.api.Test;

/** T3-73: fms.journal.enabled 가 false(기본)면 보관하지 않고, true 면 Redis 보관소를 쓴다(연결은 처음 쓸 때). */
class FmsConfigurationJournalTest {

    @Test
    void disabledByDefaultUsesNoop() {
        assertSame(FmsJournal.NOOP, FmsConfiguration.journalFor(false, "redis://localhost:6379"));
    }

    @Test
    void enabledUsesRedisWithoutConnectingYet() {
        FmsJournal j = FmsConfiguration.journalFor(true, "redis://127.0.0.1:1"); // 만들 때 연결하지 않아 실패하지 않는다
        assertInstanceOf(RedisStreamJournal.class, j);
        ((RedisStreamJournal) j).close();
    }
}
