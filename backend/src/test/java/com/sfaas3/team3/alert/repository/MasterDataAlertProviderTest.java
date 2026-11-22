package com.sfaas3.team3.alert.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sfaas3.team3.alert.domain.AlertMasterData;
import com.sfaas3.team3.alert.domain.AlertSettings;
import com.sfaas3.team3.masterdata.service.MasterDataQueryService;
import com.sfaas3.team3.masterdata.support.FakeMasterDataReader;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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

    // ---- T3-98 통로 노드의 BF까지 시간 (실제 기준정보, 빈 차 속도는 거리표 열 이름 "time_empty_s (1.2 m/s)") ----

    @Test
    void 차체_통로_노드마다_BF_출구까지_시간을_거리표와_같은_속도로_올림해_만든다() {
        AlertMasterData m = provider().master();

        assertThat(m.timeToBfAt("D_BF")).contains(0.0);
        assertThat(m.timeToBfAt("V_BF")).contains(7.0);  // 7.8 m ÷ 1.2 = 6.5 → 올림 7
        assertThat(m.timeToBfAt("V_Q1")).contains(25.0); // 22.1 + 7.8 = 29.9 m ÷ 1.2 = 24.9 → 25
        assertThat(m.timeToBfAt("V_S4")).contains(44.0); // 22.5 + 29.9 = 52.4 m ÷ 1.2 = 43.7 → 44
        assertThat(m.timeToBfAt("D_S4")).contains(47.0); // 스테이션 노드는 거리표 값 그대로(ST-S4-N → ST-BF-OUT)
        assertThat(m.timeToBfAt("D_WB")).contains(18.0); // 거리표 ST-WAIT-B
        assertThat(m.timeToBfAt("N_WH")).isEmpty();      // 부품 통로망은 차체 AGV 가 못 간다
        assertThat(m.timeToBfAt("NOPE")).isEmpty();
    }

    @Test
    void 달리는_중이면_다음_노드_시간에_지금_간선_전체_시간을_더한다() {
        AlertMasterData m = provider().master();

        assertThat(m.timeToBfVia("V_S4", "V_Q1")).contains(44.0); // V_Q1 25 + 간선 22.5 m ÷ 1.2 = 18.75 → 19
        assertThat(m.timeToBfVia("V_Q1", "V_BF")).contains(26.0); // V_BF 7 + 간선 22.1 m ÷ 1.2 = 18.4 → 19
        assertThat(m.timeToBfVia("V_S4", "NOPE")).isEmpty();
        assertThat(m.timeToBfVia("V_S4", "V_S1")).isEmpty();      // 이어진 간선이 아니다
    }

    @Test
    void 빈_차_속도는_거리표_시간_열_이름에_적힌_값을_쓴다() {
        renameTimeColumn("time_empty_s (1.2 m/s)", "time_empty_s (2.0 m/s)");

        AlertMasterData m = provider().master();

        assertThat(m.timeToBfAt("V_S4")).contains(27.0); // 52.4 m ÷ 2.0 = 26.2 → 27
        assertThat(m.timeToBfAt("V_BF")).contains(4.0);  // 7.8 m ÷ 2.0 = 3.9 → 4
        assertThat(m.timeToBfAt("D_S4")).contains(47.0); // 스테이션 노드는 거리표 값 그대로
    }

    @Test
    void 거리표_열_이름에_속도가_없으면_통로_노드_시간을_만들지_않는다() {
        renameTimeColumn("time_empty_s (1.2 m/s)", "time_empty_s");

        AlertMasterData m = provider().master();

        assertThat(m.timeToBfAt("V_S4")).isEmpty();      // 속도를 가정하지 않는다
        assertThat(m.timeToBfAt("D_S4")).contains(47.0); // 스테이션 노드는 지금처럼
    }

    @Test
    void 운영_기준_무적재_속도가_거리표와_다르면_경고만_남기고_거리표_속도를_쓴다(CapturedOutput output) {
        reader.editRow("settings.json", "item", "AGV 무적재 속도", row -> row.put("value", 1.5));

        AlertMasterData m = provider().master();

        assertThat(m.timeToBfAt("V_S4")).contains(44.0);
        assertThat(output.getOut()).contains("AGV 무적재 속도", "1.5", "1.2");
    }

    @Test
    void 통로_시간을_더해도_키트_값이_그대로_남는다() { // T3-93 + T3-98 합친 뒤 안전장치: withAisleTimes 가 키트를 잃지 않는다
        AlertMasterData m = provider().master();

        assertThat(m.specKits()).containsEntry("CARGO", "KIT-S2");
        assertThat(m.kitStationZones()).containsEntry("ST-S2-S", "S2");
        assertThat(m.nodeTimeToBf()).isNotEmpty();
        assertThat(m.edgeTimeEmpty()).isNotEmpty();
    }

    // ---- T3-109 단방향 간선: 노드 → BF 시간은 간선 방향을 따른다 ----

    @Test
    void 단방향_간선은_정방향으로만_BF까지_시간을_센다() {
        // 작은 순환로: V_Q1 → V_BF → D_BF → V_S4 → V_Q1 (모두 단방향), V_S4 – V_S3 양방향
        reader.put("edges.json", List.of(
                edge("V_Q1", "V_BF", 12, "단방향"),
                edge("V_BF", "D_BF", 6, "단방향"),
                edge("D_BF", "V_S4", 6, "단방향"),
                edge("V_S4", "V_Q1", 12, "단방향"),
                edge("V_S4", "V_S3", 6, "양방향")));

        AlertMasterData m = provider().master();

        assertThat(m.timeToBfAt("V_BF")).contains(5.0);  // 6 m ÷ 1.2 = 5
        assertThat(m.timeToBfAt("V_Q1")).contains(15.0); // 12 + 6 = 18 m ÷ 1.2 = 15
        assertThat(m.timeToBfAt("V_S4")).contains(25.0); // 12 + 12 + 6 = 30 m ÷ 1.2 = 25 (D_BF → V_S4 를 거꾸로 6 m 로 가지 않는다)
        assertThat(m.timeToBfAt("V_S3")).contains(30.0); // 양방향 6 m + 30 m = 36 m ÷ 1.2 = 30
        assertThat(m.timeToBfVia("V_S4", "V_Q1")).contains(25.0); // V_Q1 15 + 간선 12 m ÷ 1.2 = 10 (간선 시간 키는 그대로)
    }

    @Test
    void 새_단방향_지도에서_BF_출구_뒤_노드는_순환로를_돌아야_BF에_닿는다() {
        MasterDataAlertProvider loop = new MasterDataAlertProvider(new MasterDataQueryService(
                FakeMasterDataReader.of(java.nio.file.Path.of("..", "docs", "design", "master-data-loop"))),
                Duration.ofSeconds(10), Set.of("Q-CV1"));

        AlertMasterData m = loop.master();

        assertThat(m.timeToBfAt("W_BF")).contains(5.0);    // 측선 대기 → D_BF 5 m (정방향)
        assertThat(m.timeToBfAt("VN_BFD")).contains(9.0);  // 측선 갈림: 5.52 + 5 = 10.52 m ÷ 1.2 = 8.8 → 9
        assertThat(m.timeToBfAt("E_BF")).contains(77.0);   // 측선 출구: 한 바퀴 91.24 m ÷ 1.2 = 76.03 → 77 (양방향이면 5 m)
        assertThat(m.timeToBfAt("VN_BFM")).contains(72.0); // 북쪽 차선 BF 서쪽: 85.72 m → 72 (양방향이면 10.52 m)
    }

    private static Map<String, Object> edge(String from, String to, double lengthM, String direction) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("from_node", from);
        row.put("to_node", to);
        row.put("network", "차체");
        row.put("length_m", lengthM);
        row.put("direction", direction);
        row.put("traffic_zone", null);
        return row;
    }

    /** 거리표의 모든 행에서 시간 열 이름을 바꾼다(값은 그대로) */
    private void renameTimeColumn(String from, String to) {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Map<String, Object> r : reader.findRows("route_matrix.json")) {
            Map<String, Object> copy = new LinkedHashMap<>();
            r.forEach((k, v) -> copy.put(k.equals(from) ? to : k, v));
            rows.add(copy);
        }
        reader.put("route_matrix.json", rows);
    }
}
