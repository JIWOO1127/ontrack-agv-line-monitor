package com.sfaas3.team3.fms.mqtt.adapter;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * T3-92: 대기 자리 복귀는 운영 기준 "대기 자리 복귀"로 켠다. 코드 기본은 꺼짐(행이 없으면 꺼짐), 저장소 기준정보는 11/21부터 켜짐(T3-98 머지 뒤).
 * 브로커에 연결하지 않는다(만들기만 하고 start 를 부르지 않음).
 */
class FmsRuntimeParkTest {
    static final Path MASTER = Path.of("..", "docs", "design", "master-data");

    FmsRuntime runtime(Path dir) throws Exception {
        return new FmsRuntime(new FmsRuntime.Config("tcp://127.0.0.1:1", "fms-park-test", dir, Duration.ofSeconds(1), 1),
                Clock.systemUTC());
    }

    @Test
    void repositoryMasterDataTurnsParkReturnOn() throws Exception {
        FmsRuntime fms = runtime(MASTER);
        try {
            assertTrue(fms.handler().parkEnabled(), "저장소 기준정보는 켜짐(T3-98 머지 뒤 켬)");
        } finally {
            fms.stop();
        }
    }

    @Test
    void settingTheRowToOffTurnsParkReturnOff(@TempDir Path tmp) throws Exception {
        try (var files = Files.list(MASTER)) {
            for (Path f : files.toList()) {
                if (Files.isRegularFile(f)) {
                    Files.copy(f, tmp.resolve(f.getFileName()));
                }
            }
        }
        Path settings = tmp.resolve("settings.json");
        String text = Files.readString(settings, StandardCharsets.UTF_8);
        String off = text.replaceFirst("(?<head>\"item\": \"대기 자리 복귀\",\\s*\"value\": )\"켜짐\"", "${head}\"꺼짐\"");
        assertTrue(!off.equals(text), "행을 꺼짐으로 바꿨다");
        Files.writeString(settings, off, StandardCharsets.UTF_8);
        FmsRuntime fms = runtime(tmp);
        try {
            assertFalse(fms.handler().parkEnabled());
        } finally {
            fms.stop();
        }
    }
}
