package com.sfaas3.team3.fms.masterdata.adapter;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * T3-ZZZ: 셀 사이클을 구역 시트(zones.json)의 cycle_sec 에서 읽는다. 파일은 바꾸지 않고 읽기만 한다.
 * 숫자가 아닌 값(S4 "사양별 셀과 같음")은 넣지 않는다 → 선행 대기 정책이 사양의 기본 셀 사이클을 쓴다.
 */
class MasterDataCellCycleTest {
    static final Map<String, Duration> EXPECTED = Map.of("S1", Duration.ofSeconds(240), "S2", Duration.ofSeconds(220),
            "S3", Duration.ofSeconds(600));

    @Test
    void readsNumericCellCyclesFromTheLoopMap() {
        assertEquals(EXPECTED, MasterDataLoader.cellCycles(Path.of("..", "docs", "design", "master-data-loop")));
    }

    @Test
    void readsTheSameCyclesFromTheOldMap() {
        assertEquals(EXPECTED, MasterDataLoader.cellCycles(Path.of("..", "docs", "design", "master-data")));
    }

    @Test
    void withoutTheZonesSheetNoCycleIsKnown(@TempDir Path tmp) {
        assertEquals(Map.of(), MasterDataLoader.cellCycles(tmp), "선행 대기만 못 할 뿐 시작은 막지 않는다");
    }

    @Test
    void onlyCellZonesWithANumberAreRead(@TempDir Path tmp) throws Exception {
        Files.writeString(tmp.resolve("zones.json"), """
                {"sheet":"구역","columns":["zone_id","zone_type","cycle_sec"],"rows":[
                  {"zone_id":"M1","zone_type":"컨베이어","cycle_sec":124},
                  {"zone_id":"S1","zone_type":"셀","cycle_sec":240},
                  {"zone_id":"S4","zone_type":"셀","cycle_sec":"사양별 셀과 같음"},
                  {"zone_id":"S5","zone_type":"셀","cycle_sec":null},
                  {"zone_id":"S6","zone_type":"셀","cycle_sec":0}
                ]}""");
        assertEquals(Map.of("S1", Duration.ofSeconds(240)), MasterDataLoader.cellCycles(tmp),
                "셀이 아니거나, 숫자가 아니거나, 0 이하이면 넣지 않는다");
    }
}
