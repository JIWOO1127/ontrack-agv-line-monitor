package com.sfaas3.team3.tracking.support;

import com.sfaas3.team3.tracking.domain.KitPolicy;
import com.sfaas3.team3.tracking.domain.MasterData;
import com.sfaas3.team3.tracking.domain.StepDef;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 시험용 기준정보. docs/design/master-data/*.json(main, PR #9)의 값과 같게 둔다.
 * 공정은 routing.json, 통신 끊김 판정 시간은 settings.json "통신 끊김 판정 시간"이다.
 * 설비 → 구역은 equipment.json zone_id, 키트 재고 기준은 inventory_policy.json 6행이다 (T3-64).
 */
public final class TestMasterData {

    private TestMasterData() {
    }

    public static MasterData basic() {
        return new MasterData(
                Set.of( // equipment.json 23대. Q-CV1은 검사 라인(Q1~Q3) 인버터
                        "IN-EQ1", "M1-EQ1", "M2-EQ1", "M3-EQ1", "M3-EQ2", "M4-EQ1", "M5-EQ1", "BF-EQ1",
                        "S1-EQ1", "S1-EQ2", "S1-PLC1", "S2-EQ1", "S2-EQ2", "S3-EQ1", "S3-EQ2", "S4-EQ1", "S4-EQ2",
                        "Q1-EQ1", "Q2-EQ1", "Q3-EQ1", "Q-CV1", "CHA-EQ1", "CHB-EQ1"),
                Set.of("IN", "M1", "M2", "M3", "M4", "M5", "BF"), // line/{zone_id}/status를 보내는 구역 (계약 2장)
                Set.of("AGV-B01", "AGV-B02", "AGV-B03", "AGV-B04", "AGV-P01", "AGV-P02"),
                Set.of("CARGO", "PASSENGER", "WAV", "CHASSIS"),
                Set.of("KIT-S1", "KIT-S2", "KIT-S3"), // kits.json kit_code (T3-47)
                routing(),
                Duration.ofSeconds(5),
                equipZones(),
                kitPolicies(),
                stationZones());
    }

    /** equipment.json equip_id → zone_id (T3-64). Q-CV1은 시트 값 그대로 "Q1~Q3" */
    public static Map<String, String> equipZones() {
        return Map.ofEntries(
                Map.entry("IN-EQ1", "IN"), Map.entry("M1-EQ1", "M1"), Map.entry("M2-EQ1", "M2"),
                Map.entry("M3-EQ1", "M3"), Map.entry("M3-EQ2", "M3"), Map.entry("M4-EQ1", "M4"),
                Map.entry("M5-EQ1", "M5"), Map.entry("BF-EQ1", "BF"),
                Map.entry("S1-EQ1", "S1"), Map.entry("S1-EQ2", "S1"), Map.entry("S1-PLC1", "S1"),
                Map.entry("S2-EQ1", "S2"), Map.entry("S2-EQ2", "S2"), Map.entry("S3-EQ1", "S3"),
                Map.entry("S3-EQ2", "S3"), Map.entry("S4-EQ1", "S4"), Map.entry("S4-EQ2", "S4"),
                Map.entry("Q1-EQ1", "Q1"), Map.entry("Q2-EQ1", "Q2"), Map.entry("Q3-EQ1", "Q3"),
                Map.entry("Q-CV1", "Q1~Q3"), Map.entry("CHA-EQ1", "CH-A"), Map.entry("CHB-EQ1", "CH-B"));
    }

    /** inventory_policy.json 6행: 구역, 키트, init_stock, max_stock, reorder_point (T3-64) */
    public static List<KitPolicy> kitPolicies() {
        return List.of(
                new KitPolicy("S1", "KIT-S1", 6, 8, 3),
                new KitPolicy("S2", "KIT-S2", 6, 8, 3),
                new KitPolicy("S3", "KIT-S3", 3, 4, 1),
                new KitPolicy("S4", "KIT-S1", 4, 6, 2),
                new KitPolicy("S4", "KIT-S2", 4, 6, 2),
                new KitPolicy("S4", "KIT-S3", 4, 6, 2));
    }

    /** stations.json station_id → zone_id (T3-71) */
    public static Map<String, String> stationZones() {
        return Map.ofEntries(
                Map.entry("ST-BF-OUT", "BF"),
                Map.entry("ST-S1-N", "S1"), Map.entry("ST-S2-N", "S2"),
                Map.entry("ST-S3-N", "S3"), Map.entry("ST-S4-N", "S4"),
                Map.entry("ST-Q1-IN", "Q1"), Map.entry("ST-KT", "KT"),
                Map.entry("ST-S1-S", "S1"), Map.entry("ST-S2-S", "S2"),
                Map.entry("ST-S3-S", "S3"), Map.entry("ST-S4-S", "S4"),
                Map.entry("ST-CHA-1", "CH-A"), Map.entry("ST-CHA-2", "CH-A"),
                Map.entry("ST-CHB-1", "CH-B"), Map.entry("ST-CHB-2", "CH-B"),
                Map.entry("ST-WAIT-B1", "CH-B"), Map.entry("ST-WAIT-B2", "CH-B"),
                Map.entry("ST-WAIT-B3", "CH-B"), Map.entry("ST-WAIT-B4", "CH-B"),
                Map.entry("ST-WAIT-P1", "CH-A"), Map.entry("ST-WAIT-P2", "CH-A"),
                Map.entry("ST-WH", "WH"));
    }

    /** routing.json 12행. 셀(seq 8)은 사양에 따라 S1~S4 중 하나라 네 개를 모두 둔다. */
    public static List<StepDef> routing() {
        List<StepDef> steps = new ArrayList<>();
        steps.add(new StepDef(1, "IN", false, false));
        int seq = 2;
        for (String id : new String[] {"M1", "M2", "M3", "M4", "M5"}) {
            steps.add(new StepDef(seq++, id, true, false));
        }
        steps.add(new StepDef(7, "BF", false, false)); // BF·OUT은 START 없음 (D-020)
        for (String id : new String[] {"S1", "S2", "S3", "S4"}) {
            steps.add(new StepDef(8, id, true, true));
        }
        steps.add(new StepDef(9, "Q1", true, true));
        steps.add(new StepDef(10, "Q2", true, true));
        steps.add(new StepDef(11, "Q3", true, true));
        steps.add(new StepDef(12, "OUT", false, false));
        return steps;
    }
}
