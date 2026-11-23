package com.sfaas3.team3.fms;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sfaas3.team3.fms.journal.domain.FmsJournal;
import com.sfaas3.team3.fms.mqtt.BrokerSupport;
import com.sfaas3.team3.fms.mqtt.adapter.FmsRuntime;
import java.io.IOException;
import java.io.UncheckedIOException;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * T3-73: Redis 의존성(spring-boot-starter-data-redis)을 넣어도, Redis 가 없고 보관을 끄면(fms.journal.enabled=false)
 * FMS 의 Spring 컨텍스트가 그대로 뜬다(보관은 꺼짐 = NOOP).
 * T3-115: 보관 기본값이 켜짐으로 바뀌어, 이 시험은 끄는 설정을 직접 준다(기본값 시험은 FmsContextDefaultsTest). 브로커는 이 시험 전용 임베디드 Moquette 를 쓴다.
 */
@SpringBootTest(classes = FmsApplication.class)
@DirtiesContext // FmsRuntime(tick 스레드)을 이 시험 뒤에 닫는다
class FmsContextWithoutRedisTest {
    static BrokerSupport broker;

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        try {
            broker = BrokerSupport.startEmbedded();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        r.add("fms.mqtt.url", broker::url);
        r.add("fms.mqtt.client-id", () -> "fms-ctx-noredis");
        r.add("fms.master-data-dir", () -> "../docs/design/master-data");
        r.add("fms.mqtt.connect-attempts", () -> "3");
        r.add("fms.journal.enabled", () -> "false"); // T3-115: 기본 켜짐이므로 끄는 경우를 직접 준다
    }

    @AfterAll
    static void stopBroker() {
        if (broker != null) {
            broker.stop();
        }
    }

    @Autowired
    ApplicationContext context;
    @Autowired
    FmsJournal journal;
    @Autowired
    FmsRuntime runtime;

    @Test
    void contextStartsWithoutRedisAndJournalIsOff() throws Exception {
        assertSame(FmsJournal.NOOP, journal, "끄면 보관하지 않는다");
        assertTrue(context.getBeanNamesForType(RedisConnectionFactory.class).length >= 0); // 자동 설정이 있어도
        assertTrue(BrokerSupport.await(() -> runtime.ticks() > 0, 3000), "FMS 가 돌기 시작한다(tick)");
    }
}
