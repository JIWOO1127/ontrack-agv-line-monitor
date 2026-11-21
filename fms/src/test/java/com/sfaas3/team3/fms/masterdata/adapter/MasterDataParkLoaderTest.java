package com.sfaas3.team3.fms.masterdata.adapter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sfaas3.team3.fms.masterdata.domain.MasterData;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** T3-92: FMS 가 AGV 별 대기 자리(agvs.home_station → 노드)와 복귀 대기 시간(운영 기준)을 읽는다. */
class MasterDataParkLoaderTest {
    static final Path DIR = Path.of("..", "docs", "design", "master-data");
    static final String ROW = "대기 자리 복귀 대기 시간";
    static final String SWITCH = "대기 자리 복귀";

    @Test
    void eachAgvHasItsOwnHomeNodeFromTheTeamMasterData() {
        MasterData md = MasterDataLoader.load(DIR);
        // T3-96 배치: 차체는 공장 동쪽 가로 일렬, 부품은 충전소 A 옆
        assertEquals(Map.of("AGV-B01", "D_WB", "AGV-B02", "D_WB2", "AGV-B03", "D_WB3", "AGV-B04", "D_WB4",
                "AGV-P01", "D_WP1", "AGV-P02", "D_WP2"), md.homeNodeOfAgv());
        assertEquals(6, md.homeNodeOfAgv().values().stream().distinct().count(), "모두 다른 자리");
    }

    @Test
    void returnWaitIsReadFromTheSettingsRow() {
        assertEquals(Duration.ofSeconds(10), MasterDataLoader.load(DIR).settings().parkReturnAfter());
    }

    @Test
    void returnWaitIsTenSecondsWithoutTheRowAndTheRowValueWhenPresent(@TempDir Path tmp) throws Exception {
        try (var files = Files.list(DIR)) {
            for (Path f : files.toList()) {
                if (Files.isRegularFile(f)) {
                    Files.copy(f, tmp.resolve(f.getFileName()));
                }
            }
        }
        Path settings = tmp.resolve("settings.json");
        String text = Files.readString(settings, StandardCharsets.UTF_8);
        assertTrue(text.contains("\"item\": \"" + ROW + "\""), "실제 기준정보에 행이 있다");

        Files.writeString(settings, text.replace("\"item\": \"" + ROW + "\"", "\"item\": \"지운 행\""),
                StandardCharsets.UTF_8);
        assertEquals(Duration.ofSeconds(10), MasterDataLoader.load(tmp).settings().parkReturnAfter(), "행이 없으면 10초(가정)");

        String seven = text.replaceFirst("(?<head>\"item\": \"" + ROW + "\",\\s*\"value\": )\\d+", "${head}7");
        Files.writeString(settings, seven, StandardCharsets.UTF_8);
        assertEquals(Duration.ofSeconds(7), MasterDataLoader.load(tmp).settings().parkReturnAfter());
    }

    @Test
    void parkReturnIsOnInTheRepositoryAndOffWithoutTheRowAndOnOnlyWhenTheRowSaysOn(@TempDir Path tmp)
            throws Exception {
        assertEquals(true, MasterDataLoader.load(DIR).settings().parkReturnEnabled(), "저장소 기준정보는 켜짐(11/21, T3-98 머지 뒤)");
        try (var files = Files.list(DIR)) {
            for (Path f : files.toList()) {
                if (Files.isRegularFile(f)) {
                    Files.copy(f, tmp.resolve(f.getFileName()));
                }
            }
        }
        Path settings = tmp.resolve("settings.json");
        String text = Files.readString(settings, StandardCharsets.UTF_8);
        String head = "(?<head>\"item\": \"" + SWITCH + "\",\\s*\"value\": )\"켜짐\"";
        assertTrue(text.matches("(?s).*" + head + ".*"), "실제 기준정보에 켜짐 행이 있다");

        Files.writeString(settings, text.replaceFirst(head, "${head}\"꺼짐\""), StandardCharsets.UTF_8);
        assertEquals(false, MasterDataLoader.load(tmp).settings().parkReturnEnabled(), "꺼짐이면 꺼짐");

        Files.writeString(settings, text.replaceFirst(head, "${head}\"아마도\""), StandardCharsets.UTF_8);
        assertEquals(false, MasterDataLoader.load(tmp).settings().parkReturnEnabled(), "켜짐이 아니면 꺼짐");

        Files.writeString(settings, text.replace("\"item\": \"" + SWITCH + "\"", "\"item\": \"지운 행\""),
                StandardCharsets.UTF_8);
        assertEquals(false, MasterDataLoader.load(tmp).settings().parkReturnEnabled(), "행이 없으면 꺼짐");
    }

    @Test
    void agvWithoutAKnownHomeStationHasNoHome(@TempDir Path tmp) throws Exception {
        try (var files = Files.list(DIR)) {
            for (Path f : files.toList()) {
                if (Files.isRegularFile(f)) {
                    Files.copy(f, tmp.resolve(f.getFileName()));
                }
            }
        }
        Path agvs = tmp.resolve("agvs.json");
        String text = Files.readString(agvs, StandardCharsets.UTF_8);
        Files.writeString(agvs, text.replaceFirst("\"ST-WAIT-B1\"", "\"ST-NONE\""), StandardCharsets.UTF_8);
        MasterData md = MasterDataLoader.load(tmp);
        assertTrue(!md.homeNodeOfAgv().containsKey("AGV-B01"), "모르는 스테이션이면 home 없음(복귀하지 않음)");
        assertEquals("D_WB2", md.homeNodeOfAgv().get("AGV-B02"));
    }
}
