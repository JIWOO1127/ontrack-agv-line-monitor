package com.sfaas3.team3.masterdata.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sfaas3.team3.masterdata.support.FakeMasterDataReader;
import com.sfaas3.team3.tracking.domain.MasterData;
import com.sfaas3.team3.tracking.domain.StepDef;
import com.sfaas3.team3.tracking.service.MasterDataProvider;
import com.sfaas3.team3.tracking.support.TestMasterData;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * 공용 조회 서비스 → M8 MasterData 매핑. 기대값 TestMasterData.basic()은 JSON을 보고 손으로 적은 값이라(T3-8 D-033)
 * 읽는 코드와 따로 나온 정답이다. 매핑 규칙은 T3-8 D-042(JsonMasterDataProvider)와 같다.
 */
class MasterDataTrackingProviderTest {

    FakeMasterDataReader reader = FakeMasterDataReader.real();

    MasterData load() {
        MasterDataProvider provider = new MasterDataTrackingProvider(new MasterDataQueryService(reader));
        return provider.load();
    }

    @Test
    void only_explicit_charger_type_excludes_communication_monitoring() {
        reader.editRow("equipment.json", "equip_id", "S1-EQ1", row -> {
            row.put("equip_type", "알 수 없음");
            row.put("das", null);
        });
        reader.editRow("equipment.json", "equip_id", "S1-EQ2", row -> row.remove("equip_type"));
        reader.editRow("equipment.json", "equip_id", "S2-EQ1", row -> row.put("equip_type", ""));
        reader.editRow("equipment.json", "equip_id", "S2-EQ2", row -> row.put("equip_type", null));
        MasterData loaded = load();
        assertThat(loaded.nonMonitoredEquipIds()).containsExactlyInAnyOrder("CHA-EQ1", "CHB-EQ1");
        for (String id : java.util.List.of("S1-EQ1", "S1-EQ2", "S2-EQ1", "S2-EQ2")) {
            assertThat(loaded.monitorsEquipment(id)).isTrue();
        }
    }

    @Test
    void 적재된_기준정보를_M8_기준정보로_바꾸면_손으로_적은_값과_같다() {
        MasterData loaded = load();
        MasterData expected = TestMasterData.basic();

        assertThat(loaded.equipIds()).isEqualTo(expected.equipIds());     // 설비 equip_id 23개
        assertThat(loaded.zoneIds()).isEqualTo(expected.zoneIds());       // 라인 status 구역 IN, M1~M5, BF
        assertThat(loaded.agvIds()).isEqualTo(expected.agvIds());         // AGV agv_id 6개
        assertThat(loaded.specCodes()).isEqualTo(expected.specCodes());   // 사양 spec_code 4개
        assertThat(loaded.kitCodes()).isEqualTo(expected.kitCodes());     // 키트 kit_code 3개 (T3-47)
        assertThat(loaded.steps()).isEqualTo(expected.steps());
        assertThat(loaded.commLostAfter()).isEqualTo(expected.commLostAfter());
        assertThat(loaded.equipZones()).isEqualTo(expected.equipZones());   // 설비 → zone_id 23대 (T3-64)
        assertThat(loaded.kitPolicies()).isEqualTo(expected.kitPolicies()); // 재고 기준 6행, 시트 순서 (T3-64)
        assertThat(loaded.stationZones()).isEqualTo(expected.stationZones()); // 스테이션 → zone_id (T3-71)
    }

    @Test
    void 공정은_라우팅_seq_순서이고_셀_행은_S1부터_S4까지_같은_seq로_펼친다() {
        assertThat(load().steps()).extracting(StepDef::seq, StepDef::stepId).containsExactly(
                org.assertj.core.groups.Tuple.tuple(1, "IN"),
                org.assertj.core.groups.Tuple.tuple(2, "M1"),
                org.assertj.core.groups.Tuple.tuple(3, "M2"),
                org.assertj.core.groups.Tuple.tuple(4, "M3"),
                org.assertj.core.groups.Tuple.tuple(5, "M4"),
                org.assertj.core.groups.Tuple.tuple(6, "M5"),
                org.assertj.core.groups.Tuple.tuple(7, "BF"),
                org.assertj.core.groups.Tuple.tuple(8, "S1"),
                org.assertj.core.groups.Tuple.tuple(8, "S2"),
                org.assertj.core.groups.Tuple.tuple(8, "S3"),
                org.assertj.core.groups.Tuple.tuple(8, "S4"),
                org.assertj.core.groups.Tuple.tuple(9, "Q1"),
                org.assertj.core.groups.Tuple.tuple(10, "Q2"),
                org.assertj.core.groups.Tuple.tuple(11, "Q3"),
                org.assertj.core.groups.Tuple.tuple(12, "OUT"));
    }

    @Test
    void 시작_시각과_판정은_라우팅의_예_아니오_값에서_온다() {
        MasterData loaded = load();

        // has_start_time "아니오": IN·BF·OUT (D-020). has_result "예 (OK/NG)": 셀·Q1~Q3
        assertThat(loaded.step("BF").orElseThrow()).isEqualTo(new StepDef(7, "BF", false, false));
        assertThat(loaded.step("M1").orElseThrow()).isEqualTo(new StepDef(2, "M1", true, false));
        assertThat(loaded.step("S3").orElseThrow()).isEqualTo(new StepDef(8, "S3", true, true));
        assertThat(loaded.step("Q2").orElseThrow()).isEqualTo(new StepDef(10, "Q2", true, true));
    }

    @Test
    void 라우팅_행_순서가_섞여_있어도_seq_순서로_둔다() {
        var routing = new java.util.ArrayList<>(reader.findRows("routing.json"));
        java.util.Collections.reverse(routing);
        reader.put("routing.json", routing);

        assertThat(load().steps()).isEqualTo(TestMasterData.basic().steps());
    }

    @Test
    void 통신_끊김_판정_시간은_운영_기준의_초_단위_값이다() {
        reader.editRow("settings.json", "item", "통신 끊김 판정 시간", r -> r.put("value", 10));

        assertThat(load().commLostAfter()).isEqualTo(Duration.ofSeconds(10));
    }

    @Test
    void 통신_끊김_판정_시간의_소수_초는_밀리초로_바꾼다() {
        reader.editRow("settings.json", "item", "통신 끊김 판정 시간", r -> r.put("value", 2.5));

        assertThat(load().commLostAfter()).isEqualTo(Duration.ofMillis(2500));
    }

    @Test
    void 통신_끊김_판정_시간의_단위가_초가_아니면_거부한다() {
        reader.editRow("settings.json", "item", "통신 끊김 판정 시간", r -> r.put("unit", "분"));

        assertThatThrownBy(this::load)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("통신 끊김 판정 시간")
                .hasMessageContaining("분");
    }

    @Test
    void 통신_끊김_판정_시간이_없거나_숫자가_아니거나_0_이하면_거부한다() {
        reader.editRow("settings.json", "item", "통신 끊김 판정 시간", r -> r.put("value", "결정 필요"));
        assertThatThrownBy(this::load).isInstanceOf(IllegalStateException.class).hasMessageContaining("통신 끊김 판정 시간");

        reader.editRow("settings.json", "item", "통신 끊김 판정 시간", r -> r.put("value", 0));
        assertThatThrownBy(this::load).isInstanceOf(IllegalStateException.class).hasMessageContaining("통신 끊김 판정 시간");

        reader.removeRows("settings.json", "item", "통신 끊김 판정 시간");
        assertThatThrownBy(this::load).isInstanceOf(IllegalStateException.class).hasMessageContaining("통신 끊김 판정 시간");
    }

    @Test
    void 기준정보가_모두_비면_빈_구조와_통신_끊김_기본값으로_만든다() { // T3-24 빈 공장 시작 (11/18 결정)
        reader = FakeMasterDataReader.empty();

        MasterData m = load();

        assertThat(m.equipIds()).isEmpty();
        assertThat(m.agvIds()).isEmpty();
        assertThat(m.specCodes()).isEmpty();
        assertThat(m.zoneIds()).isEmpty();
        assertThat(m.commLostAfter()).isEqualTo(Duration.ofSeconds(5)); // EmptyMasterDataDefaults
    }

    @Test
    void 일부_시트만_비면_빈_구조로_보지_않고_거부한다() {
        reader.put("routing.json", java.util.List.of());

        assertThatThrownBy(this::load).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("기준정보가 적재되지 않았다").hasMessageContaining("라우팅");
    }

    @Test
    void AGV_행을_더하면_M8_AGV_목록에도_생긴다() {
        Map<String, Object> agv = new LinkedHashMap<>(reader.findRows("agvs.json").getFirst());
        agv.put("agv_id", "AGV-B05");
        reader.addRow("agvs.json", agv);

        assertThat(load().agvIds()).contains("AGV-B05").hasSize(7);
    }

    @Test
    void 셀_구역이_아닌_사양_셀은_공정에_넣지_않는다() {
        // CHASSIS의 셀 칸은 "없음"이다(KNOWN_GAPS specs.cell). 구역 시트에서 zone_type이 "셀"인 것만 셀 공정이 된다
        assertThat(load().steps()).extracting(StepDef::stepId).doesNotContain("없음");
    }

    @Test
    void 라인_구역의_끝인_BF가_라우팅에_없으면_거부한다() {
        reader.removeRows("routing.json", "zone_id", "BF");

        assertThatThrownBy(this::load).isInstanceOf(IllegalStateException.class).hasMessageContaining("BF");
    }

    @Test
    void 같은_기준정보로_두_번_읽어도_같다() {
        assertThat(load()).isEqualTo(load());
    }
}
