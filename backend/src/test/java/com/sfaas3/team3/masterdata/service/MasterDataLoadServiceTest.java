package com.sfaas3.team3.masterdata.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sfaas3.team3.masterdata.domain.MasterDataSet;
import com.sfaas3.team3.masterdata.domain.MasterDataSheets;
import com.sfaas3.team3.masterdata.domain.StoredRow;
import com.sfaas3.team3.masterdata.repository.InMemoryMasterDataStore;
import com.sfaas3.team3.masterdata.repository.MasterDataFileReader;
import com.sfaas3.team3.masterdata.support.MasterDataFixture;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * 적재 정책(트랜잭션 밖의 규칙). 실제 트랜잭션·롤백은 MasterDataPostgresIntegrationTest.
 */
class MasterDataLoadServiceTest {

    static final int TOTAL_ROWS = 6 + 50 + 36 + 23 + 6 + 3 + 38 + 5 + 144 + 15 + 12 + 33 + 4 + 18 + 26 + 19;

    InMemoryMasterDataStore store = new InMemoryMasterDataStore();
    MasterDataLoadService service = new MasterDataLoadService(store);

    static MasterDataSet realData() {
        MasterDataCheck check = new MasterDataValidator(new MasterDataFileReader()).check(MasterDataFixture.REAL_DIR);
        assertThat(check.errors()).isEmpty();
        return check.data();
    }

    @Test
    void 빈_DB에는_16개_시트의_모든_행을_넣는다() {
        LoadResult result = service.load(realData());

        assertThat(result.inserted()).isEqualTo(TOTAL_ROWS);
        assertThat(result.unchanged()).isZero();
        assertThat(store.count()).isEqualTo(TOTAL_ROWS);
        assertThat(store.insertCalls).containsExactlyElementsOf(MasterDataSheets.fileNames());
    }

    @Test
    void 같은_JSON으로_다시_시작하면_아무것도_바뀌지_않는다() {
        service.load(realData());
        List<StoredRow> first = store.findAll();

        LoadResult again = service.load(realData());

        assertThat(again.inserted()).isZero();
        assertThat(again.unchanged()).isEqualTo(TOTAL_ROWS);
        assertThat(store.findAll()).containsExactlyElementsOf(first);
    }

    @Test
    void DB_값이_JSON과_다르면_덮어쓰지_않고_실패한다() {
        service.load(realData());
        StoredRow bf = store.findAll().stream()
                .filter(r -> r.sheetFile().equals("zones.json") && r.rowKey().equals("BF"))
                .findFirst().orElseThrow();
        StoredRow changed = new StoredRow("zones.json", "BF", bf.rowNo(), bf.dataJson().replace("분기 버퍼", "옛 이름"));
        store.put(changed);
        List<StoredRow> before = store.findAll();

        assertThatThrownBy(() -> service.load(realData()))
                .isInstanceOf(MasterDataConflictException.class)
                .hasMessageContaining("zones.json")
                .hasMessageContaining("BF");
        assertThat(store.findAll()).containsExactlyElementsOf(before);
    }

    @Test
    void DB에만_있는_행이_있으면_지우지_않고_실패한다() {
        service.load(realData());
        store.put(new StoredRow("agvs.json", "AGV-B09", 99, "{\"agv_id\":\"AGV-B09\"}"));
        int before = store.count();

        assertThatThrownBy(() -> service.load(realData()))
                .isInstanceOf(MasterDataConflictException.class)
                .hasMessageContaining("AGV-B09");
        assertThat(store.count()).isEqualTo(before);
    }

    @Test
    void 충돌이_있으면_빠진_행도_넣지_않는다() {
        service.load(realData());
        store.put(new StoredRow("agvs.json", "AGV-B09", 99, "{\"agv_id\":\"AGV-B09\"}"));
        store.insertCalls.clear();

        assertThatThrownBy(() -> service.load(realData())).isInstanceOf(MasterDataConflictException.class);
        assertThat(store.insertCalls).isEmpty();
    }
}
