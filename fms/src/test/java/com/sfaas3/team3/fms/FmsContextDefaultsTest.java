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
 * T3-115: 옵션 없이 띄우면 시연 구성으로 뜬다. 교차로 점유·배차 기록 보관·2구간 선행 대기가 모두 켜진다.
 * 점유는 단방향 순환로 지도를 전제로 하므로 기준정보는 master-data-loop 를 준다. Redis 는 없는 포트(경고만 남고 돈다).
 */
@SpringBootTest(classes = FmsApplication.class)
@DirtiesContext
class FmsContextDefaultsTest {
    static BrokerSupport broker;

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        try {
            broker = BrokerSupport.startEmbedded();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        r.add("fms.mqtt.url", broker::url);
        r.add("fms.mqtt.client-id", () -> "fms-ctx-defaults");
        r.add("fms.master-data-dir", () -> "../docs/design/master-data-loop");
        r.add("fms.mqtt.connect-attempts", () -> "3");
        r.add("fms.journal.redis-url", () -> "redis://127.0.0.1:1"); // 기본값(켜짐)만 보고, 실제 Redis 는 붙지 않는다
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
    void 옵션_없이_띄우면_점유_보관_선행대기가_켜진다() throws Exception {
        assertInstanceOf(RedisStreamJournal.class, journal, "배차 기록 보관 기본 켜짐");
        assertTrue(runtime.trafficEnabled(), "교차로 점유 기본 켜짐");
        assertTrue(runtime.preStageEnabled(), "2구간 선행 대기 기본 켜짐");
        assertTrue(BrokerSupport.await(() -> runtime.ticks() > 0, 3000), "FMS 가 돈다");
    }
}
