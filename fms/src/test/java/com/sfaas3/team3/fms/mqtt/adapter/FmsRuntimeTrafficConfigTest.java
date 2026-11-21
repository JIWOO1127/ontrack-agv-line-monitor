package com.sfaas3.team3.fms.mqtt.adapter;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import org.junit.jupiter.api.Test;

/** T3-42 2-2: 점유는 설정으로 켠다. 만들기만 하고 브로커에는 붙지 않는다(start 를 부르지 않는다). */
class FmsRuntimeTrafficConfigTest {
    static final Path MASTER = Path.of("..", "docs", "design", "master-data");

    private static FmsRuntime.Config config() {
        return new FmsRuntime.Config("tcp://localhost:1883", "fms-traffic-cfg", MASTER, Duration.ofSeconds(1), 1);
    }

    @Test
    void trafficIsOffByDefault() throws Exception {
        assertFalse(new FmsRuntime(config(), Clock.systemUTC()).trafficEnabled());
        assertFalse(new FmsRuntime(config(), Clock.systemUTC(), FmsRuntime.TrafficConfig.off()).trafficEnabled());
    }

    @Test
    void trafficCanBeSwitchedOnWithTheTeamMasterData() throws Exception {
        FmsRuntime fms = new FmsRuntime(config(), Clock.systemUTC(),
                new FmsRuntime.TrafficConfig(true, 2, Duration.ofSeconds(3)));
        assertTrue(fms.trafficEnabled());
    }

    @Test
    void invalidTrafficSettingsFailAtStartupNotLater() {
        assertThrows(IllegalArgumentException.class, () -> new FmsRuntime(config(), Clock.systemUTC(),
                new FmsRuntime.TrafficConfig(true, 0, Duration.ofSeconds(3))));
        assertThrows(IllegalArgumentException.class, () -> new FmsRuntime(config(), Clock.systemUTC(),
                new FmsRuntime.TrafficConfig(true, 2, Duration.ofSeconds(-1))));
    }

    @Test
    void aDisabledConfigDoesNotEvenReadTheTrafficSheets() throws Exception {
        // 꺼져 있으면 점유용 기준정보 해석을 하지 않는다: 기존 동작과 완전히 같다
        FmsRuntime fms = new FmsRuntime(config(), Clock.systemUTC(),
                new FmsRuntime.TrafficConfig(false, 0, Duration.ofSeconds(-1)));
        assertFalse(fms.trafficEnabled());
    }
}
