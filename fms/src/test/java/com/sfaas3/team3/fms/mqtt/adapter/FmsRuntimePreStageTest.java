package com.sfaas3.team3.fms.mqtt.adapter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sfaas3.team3.fms.journal.domain.FmsJournal;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import org.junit.jupiter.api.Test;

/**
 * T3-ZZZ: 선행 대기는 환경 변수(FMS_PRESTAGE_ENABLED)로만 켠다. 기본은 꺼짐이고 기준정보는 바꾸지 않는다.
 * 브로커에 연결하지 않는다(만들기만 하고 start 를 부르지 않음).
 */
class FmsRuntimePreStageTest {
    static final Path MASTER = Path.of("..", "docs", "design", "master-data-loop");
    static final FmsRuntime.Config CFG = new FmsRuntime.Config("tcp://127.0.0.1:1", "fms-prestage-test", MASTER,
            Duration.ofSeconds(1), 1);

    @Test
    void offByDefault() throws Exception {
        FmsRuntime fms = new FmsRuntime(CFG, Clock.systemUTC());
        try {
            assertFalse(fms.handler().preStageEnabled());
        } finally {
            fms.stop();
        }
    }

    @Test
    void defaultConfigIsOffWithMargin20AndTimeout60() {
        FmsRuntime.PreStageConfig off = FmsRuntime.PreStageConfig.off();
        assertFalse(off.enabled());
        assertEquals(Duration.ofSeconds(20), off.margin());
        assertEquals(Duration.ofSeconds(60), off.timeout());
    }

    @Test
    void turnedOnByConfig() throws Exception {
        FmsRuntime fms = new FmsRuntime(CFG, Clock.systemUTC(), FmsRuntime.TrafficConfig.off(), FmsJournal.NOOP,
                Duration.ofHours(24),
                new FmsRuntime.PreStageConfig(true, Duration.ofSeconds(20), Duration.ofSeconds(60)));
        try {
            assertTrue(fms.handler().preStageEnabled());
        } finally {
            fms.stop();
        }
    }
}
