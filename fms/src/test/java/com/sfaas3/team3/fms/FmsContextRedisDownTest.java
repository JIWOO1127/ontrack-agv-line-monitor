package com.sfaas3.team3.fms;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sfaas3.team3.fms.journal.adapter.RedisStreamJournal;
import com.sfaas3.team3.fms.journal.domain.FmsJournal;
import com.sfaas3.team3.fms.mqtt.BrokerSupport;
import com.sfaas3.team3.fms.mqtt.adapter.FmsRuntime;
import java.io.IOException;
import java.io.UncheckedIOException;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * T3-73: 보관을 켰는데(fms.journal.enabled=true) Redis 가 없어도 FMS 는 켜지고 돈다.
 * Redis 연결은 처음 쓸 때 만들고, 실패하면 경고만 남긴다(배차가 Redis 때문에 멈추면 안 된다).
 */
@SpringBootTest(classes = FmsApplication.class)
@DirtiesContext
class FmsContextRedisDownTest {
    static BrokerSupport broker;

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        try {
            broker = BrokerSupport.startEmbedded();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        r.add("fms.mqtt.url", broker::url);
        r.add("fms.mqtt.client-id", () -> "fms-ctx-redisdown");
        r.add("fms.master-data-dir", () -> "../docs/design/master-data");
        r.add("fms.mqtt.connect-attempts", () -> "3");
        r.add("fms.journal.enabled", () -> "true");
        r.add("fms.journal.redis-url", () -> "redis://127.0.0.1:1"); // 아무도 없는 포트
    }

    @AfterAll
    static void stopBroker() {
        if (broker != null) {
            broker.stop();
        }
    }

    @Autowired
    FmsJournal journal;
    @Autowired
    FmsRuntime runtime;

    @Test
    void contextStartsAndTicksEvenWhenRedisIsDown() throws Exception {
        assertInstanceOf(RedisStreamJournal.class, journal);
        assertTrue(BrokerSupport.await(() -> runtime.ticks() > 0, 3000), "Redis 가 없어도 FMS 가 돈다");
    }
}
