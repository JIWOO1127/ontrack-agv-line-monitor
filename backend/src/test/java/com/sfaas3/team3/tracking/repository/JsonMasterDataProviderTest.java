package com.sfaas3.team3.tracking.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sfaas3.team3.tracking.domain.MasterData;
import com.sfaas3.team3.tracking.support.TestMasterData;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * 기준정보 JSON(docs/design/master-data) → MasterData.
 * 기대값 TestMasterData.basic()은 JSON을 보고 손으로 적은 값이라, 읽는 코드와 따로 나온 정답이다.
 */
class JsonMasterDataProviderTest {

    private static final Path MASTER_DATA_DIR = Path.of("..", "docs", "design", "master-data");

    @Test
    void 기준정보_JSON을_읽으면_시험용_기준정보와_같다() {
        MasterData loaded = new JsonMasterDataProvider(MASTER_DATA_DIR).load();

        MasterData expected = TestMasterData.basic();
        assertThat(loaded.equipIds()).isEqualTo(expected.equipIds());
        assertThat(loaded.zoneIds()).isEqualTo(expected.zoneIds());
        assertThat(loaded.agvIds()).isEqualTo(expected.agvIds());
        assertThat(loaded.specCodes()).isEqualTo(expected.specCodes());
        assertThat(loaded.kitCodes()).isEqualTo(expected.kitCodes()); // T3-47
        assertThat(loaded.steps()).isEqualTo(expected.steps());
        assertThat(loaded.commLostAfter()).isEqualTo(expected.commLostAfter());
        assertThat(loaded.stationZones()).isEqualTo(expected.stationZones());
        assertThat(loaded.nonMonitoredEquipIds()).containsExactlyInAnyOrder("CHA-EQ1", "CHB-EQ1");
        assertThat(loaded.monitorsEquipment("S1-EQ1")).isTrue();
    }

    @Test
    void 폴더가_없으면_경로를_알려_주며_실패한다() {
        Path missing = Path.of("no-such-master-data");

        assertThatThrownBy(() -> new JsonMasterDataProvider(missing).load())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("no-such-master-data");
    }
}
