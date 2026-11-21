package com.sfaas3.team3.masterdata.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sfaas3.team3.masterdata.domain.SheetRows;
import com.sfaas3.team3.masterdata.support.FakeMasterDataReader;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * 공용 조회 규칙: REST(GET /api/master-data/{sheet})와 M8이 같은 서비스·같은 저장소(MasterDataReader)로 읽는다.
 */
class MasterDataQueryServiceTest {

    MasterDataQueryService service = new MasterDataQueryService(FakeMasterDataReader.real());

    @Test
    void 허용한_시트는_시트_순서대로_모든_행을_돌려준다() {
        SheetRows nodes = service.findApiSheet("nodes").orElseThrow();

        assertThat(nodes.sheet()).isEqualTo("nodes");
        assertThat(nodes.sheetName()).isEqualTo("노드");
        assertThat(nodes.rows()).hasSize(46);
        assertThat(nodes.rows().getFirst())
                .containsEntry("node_id", "N_WH")
                .containsEntry("x", 8)
                .containsEntry("y", 39.4)
                .containsEntry("network", "부품");
    }

    @Test
    void 허용_목록은_라우팅과_운영_기준을_포함한_11개_시트다() {
        assertThat(MasterDataQueryService.API_SHEETS).containsExactly(
                "zones", "stations", "nodes", "edges", "routes", "equipment", "agvs", "specs", "codes",
                "routing", "settings");
        for (String sheet : MasterDataQueryService.API_SHEETS) {
            assertThat(service.findApiSheet(sheet)).as(sheet).isPresent();
        }
    }

    @Test
    void 허용한_시트인데_적재된_행이_없으면_빈_목록이다() {
        MasterDataQueryService emptyService = new MasterDataQueryService(FakeMasterDataReader.empty());

        Optional<SheetRows> zones = emptyService.findApiSheet("zones");

        assertThat(zones).isPresent();
        assertThat(zones.get().sheetName()).isEqualTo("구역");
        assertThat(zones.get().rows()).isEmpty();
    }

    @Test
    void 모르는_시트와_허용하지_않은_시트는_없음으로_구분한다() {
        assertThat(service.findApiSheet("no-such-sheet")).isEmpty();
        assertThat(service.findApiSheet("kits")).isEmpty();        // 있는 시트지만 API 허용 목록 밖
        assertThat(service.findApiSheet("zones.json")).isEmpty();  // 파일 이름이 아니라 시트 키로 찾는다
        assertThat(service.findApiSheet("ZONES")).isEmpty();
        assertThat(service.findApiSheet("")).isEmpty();
        assertThat(service.findApiSheet(null)).isEmpty();
    }

    @Test
    void 돌려준_행은_바꿀_수_없다() {
        List<Map<String, Object>> rows = service.findApiSheet("zones").orElseThrow().rows();

        assertThatThrownBy(() -> rows.add(Map.of())).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> rows.getFirst().put("x", 0)).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void 내부_조회는_16개_시트_모두_읽고_모르는_시트는_거부한다() {
        assertThat(service.rows("routing")).hasSize(12);
        assertThat(service.rows("settings")).hasSize(38); // T3-75 "AGV 진행 없음 판정 시간", T3-92 "대기 자리 복귀"·"대기 자리 복귀 대기 시간" 추가
        assertThatThrownBy(() -> service.rows("no-such-sheet"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("no-such-sheet");
    }

    @Test
    void 같은_시트를_두_번_읽어도_같다() {
        assertThat(service.findApiSheet("edges")).isEqualTo(service.findApiSheet("edges"));
    }
}
