package com.sfaas3.team3.alert.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sfaas3.team3.alert.domain.AlertMasterData;
import com.sfaas3.team3.alert.domain.AlertSettings;
import com.sfaas3.team3.masterdata.service.MasterDataQueryService;
import com.sfaas3.team3.masterdata.support.FakeMasterDataReader;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/** M9 기준값·기준정보를 M7 공용 조회 서비스로 읽는다. 기준정보는 docs/design/master-data 실제 JSON */
@ExtendWith(OutputCaptureExtension.class)
class MasterDataAlertProviderTest {

    private final FakeMasterDataReader reader = FakeMasterDataReader.real();

    private MasterDataAlertProvider provider() {
        return new MasterDataAlertProvider(new MasterDataQueryService(reader), Duration.ofSeconds(10),
                Set.of("Q-CV1"));
    }

    @Test
    void 운영_기준_시트에서_정지_권고_기준값을_읽는다() {
        AlertSettings s = provider().settings();

        assertThat(s.takt()).isEqualTo(124);            // 정격 택트
        assertThat(s.bfCapacity()).isEqualTo(2);        // BF 버퍼 칸 수
        assertThat(s.warnBelow()).isEqualTo(124);       // 정지 권고 주의 기준
        assertThat(s.criticalBelow()).isZero();         // 정지 권고 기준
        assertThat(s.clearAtOrAbove()).isEqualTo(154);  // 정지 권고 해제 기준
        assertThat(s.judgePeriod()).isEqualTo(Duration.ofSeconds(1)); // 정지 권고 판정 주기
        assertThat(s.chargeEntryPct()).isEqualTo(20);   // 충전 진입 기준
        assertThat(s.clearHold()).isEqualTo(Duration.ofSeconds(10)); // 설정값
        assertThat(s.commLostAfter()).isEqualTo(Duration.ofSeconds(5)); // 통신 끊김 판정 시간 (재시작 뒤 AGV 기다림, D-065)
        assertThat(s.agvStallAfter()).isEqualTo(Duration.ofSeconds(20)); // AGV 진행 없음 판정 시간 (T3-75)
    }

    @Test
    void 검사_라인_기준값이_결정_필요면_null() {
        AlertSettings s = provider().settings();

        assertThat(s.inspectionIdleStop()).isNull();
        assertThat(s.inspectionRestartMargin()).isNull();
    }

    @Test
    void 필요한_운영_기준_행이_없으면_시작할_때_알린다() {
        reader.removeRows("settings.json", "item", "정지 권고 해제 기준");

        assertThatThrownBy(() -> provider().settings()).hasMessageContaining("정지 권고 해제 기준");
    }

    @Test
    void AGV_진행_없음_판정_시간_행이_없으면_기본_20초를_쓰고_로그를_한_번_남긴다(CapturedOutput output) {
        reader.removeRows("settings.json", "item", "AGV 진행 없음 판정 시간");

        AlertSettings s = provider().settings();

        assertThat(s.agvStallAfter()).isEqualTo(Duration.ofSeconds(20));
        assertThat(output.getAll().split("AGV 진행 없음 판정 시간", -1)).hasSize(2); // 메시지가 정확히 한 번
    }

    @Test
    void AGV_진행_없음_판정_시간_행이_있으면_그_값을_쓴다(CapturedOutput output) {
        reader.editRow("settings.json", "item", "AGV 진행 없음 판정 시간", row -> row.put("value", 30));

        AlertSettings s = provider().settings();

        assertThat(s.agvStallAfter()).isEqualTo(Duration.ofSeconds(30));
        assertThat(output.getAll()).doesNotContain("AGV 진행 없음 판정 시간");
    }

    @Test
    void 기준정보가_모두_비면_운영_기준_기본값과_빈_계산용_기준정보를_쓴다() { // T3-24 빈 공장 시작 (11/18 결정)
        MasterDataAlertProvider empty = new MasterDataAlertProvider(
                new MasterDataQueryService(FakeMasterDataReader.empty()), Duration.ofSeconds(10), Set.of("Q-CV1"));

        AlertSettings s = empty.settings();
        assertThat(s.takt()).isEqualTo(124);
        assertThat(s.bfCapacity()).isEqualTo(2);
        assertThat(s.warnBelow()).isEqualTo(124);
        assertThat(s.criticalBelow()).isZero();
        assertThat(s.clearAtOrAbove()).isEqualTo(154);
        assertThat(s.judgePeriod()).isEqualTo(Duration.ofSeconds(1));
        assertThat(s.chargeEntryPct()).isEqualTo(20);
        assertThat(s.inspectionIdleStop()).isNull();
        assertThat(s.inspectionRestartMargin()).isNull();
        assertThat(s.clearHold()).isEqualTo(Duration.ofSeconds(10));
        assertThat(s.commLostAfter()).isEqualTo(Duration.ofSeconds(5));

        AlertMasterData m = empty.master();
        assertThat(m.bfZone()).isNull();
        assertThat(m.bfStation()).isNull();
        assertThat(m.mainZones()).isEmpty();
        assertThat(m.bodyAgvIds()).isEmpty();
        assertThat(m.specCells()).isEmpty();
        assertThat(m.inverterEquipIds()).containsExactly("Q-CV1"); // 설정에서 온 값은 그대로
    }

    @Test
    void 기준정보에서_계산에_쓰는_값을_만든다() {
        AlertMasterData m = provider().master();

        assertThat(m.mainZones()).containsExactly("M1", "M2", "M3", "M4", "M5");
        assertThat(m.bfZone()).isEqualTo("BF");
        assertThat(m.bfStation()).isEqualTo("ST-BF-OUT");
        assertThat(m.specCells()).containsEntry("CARGO", List.of("S2", "S4")).containsEntry("CHASSIS", List.of());
        assertThat(m.cellCycles()).containsEntry("S2", 220.0).doesNotContainKey("S4"); // S4는 "사양별 셀과 같음"
        assertThat(m.cellEquipments().get("S2")).containsExactlyInAnyOrder("S2-EQ1", "S2-EQ2");
        assertThat(m.nodeStations()).containsEntry("D_WB", "ST-WAIT-B1");
        assertThat(m.timeToBfFrom("D_WB")).contains(18.0); // 거리표 ST-WAIT-B1 → ST-BF-OUT time_empty_s
        assertThat(m.timeToBfFrom("D_WB4")).contains(26.0); // B4 대기 자리는 동쪽 끝이라 BF까지 더 걸린다
        assertThat(m.timeToBfFrom("D_BF")).contains(0.0);
        assertThat(m.bodyAgvIds()).containsExactlyInAnyOrder("AGV-B01", "AGV-B02", "AGV-B03", "AGV-B04");
        assertThat(m.inverterEquipIds()).containsExactly("Q-CV1"); // 설정값
        assertThat(m.equipIds()).contains("S2-EQ1", "Q-CV1", "CHA-EQ1", "CHB-EQ1");
        assertThat(m.nonMonitoredEquipIds()).containsExactlyInAnyOrder("CHA-EQ1", "CHB-EQ1");
    }

    @Test
    void 키트_시트에서_사양별_키트를_스테이션_시트에서_키트_하역_셀을_읽는다() { // T3-93
        AlertMasterData m = provider().master();

        assertThat(m.specKits()).containsExactlyInAnyOrderEntriesOf(
                java.util.Map.of("PASSENGER", "KIT-S1", "CARGO", "KIT-S2", "WAV", "KIT-S3"));
        assertThat(m.kitStationZones()).containsExactlyInAnyOrderEntriesOf(
                java.util.Map.of("ST-S1-S", "S1", "ST-S2-S", "S2", "ST-S3-S", "S3", "ST-S4-S", "S4"));
    }

    @Test
    void 빈_기준정보면_키트_값도_비어_있다() {
        AlertMasterData m = new MasterDataAlertProvider(new MasterDataQueryService(FakeMasterDataReader.empty()),
                Duration.ofSeconds(10), Set.of("Q-CV1")).master();

        assertThat(m.specKits()).isEmpty();
        assertThat(m.kitStationZones()).isEmpty();
    }
}
