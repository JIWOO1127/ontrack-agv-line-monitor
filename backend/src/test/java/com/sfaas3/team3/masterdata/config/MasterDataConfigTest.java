package com.sfaas3.team3.masterdata.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sfaas3.team3.masterdata.repository.InMemoryMasterDataStore;
import com.sfaas3.team3.masterdata.repository.MasterDataFileReader;
import com.sfaas3.team3.masterdata.repository.MasterDataReader;
import com.sfaas3.team3.masterdata.service.MasterDataInvalidException;
import com.sfaas3.team3.masterdata.service.MasterDataLoadService;
import com.sfaas3.team3.masterdata.service.MasterDataStartupService;
import com.sfaas3.team3.masterdata.service.MasterDataValidator;
import com.sfaas3.team3.masterdata.support.FakeMasterDataReader;
import org.junit.jupiter.api.Test;

/**
 * 시작할 때 기준정보 처리(예전 MasterDataStartupRunner의 동작 + 읽기 저장소 선택).
 * 읽기 저장소 빈을 만들 때 검사·적재를 하므로, 기준정보를 쓰는 빈(M8 등)은 항상 검사가 끝난 뒤에 만들어진다.
 */
class MasterDataConfigTest {

    InMemoryMasterDataStore store = new InMemoryMasterDataStore();
    MasterDataStartupService service = new MasterDataStartupService(
            new MasterDataValidator(new MasterDataFileReader()), new MasterDataLoadService(store));
    /** load-to-db=true일 때 쓰는 DB 읽기 저장소 자리(실제로는 JdbcMasterDataStore) */
    MasterDataReader dbReader = FakeMasterDataReader.empty();

    MasterDataReader start(boolean enabled, String dir, boolean loadToDb) {
        return new MasterDataConfig().masterDataReader(new MasterDataProperties(enabled, dir, loadToDb), service, dbReader);
    }

    @Test
    void 기본_경로_backend_기준_으로_검사를_통과하면_검사한_기준정보를_메모리에서_읽는다() {
        MasterDataReader reader = start(true, "../docs/design/master-data", false);

        assertThat(reader.findRows("zones.json")).hasSize(19);
        assertThat(reader.findRows("nodes.json").getFirst()).containsEntry("node_id", "N_W1");
        assertThat(store.count()).isZero(); // DB 적재 꺼짐
    }

    @Test
    void DB_적재를_켜면_적재한_뒤_DB_읽기_저장소를_쓴다() {
        MasterDataReader reader = start(true, "../docs/design/master-data", true);

        assertThat(reader).isSameAs(dbReader);
        assertThat(store.count()).isEqualTo(438); // 16개 파일 행 수 합
    }

    @Test
    void 폴더가_틀리면_시작을_멈춘다() {
        assertThatThrownBy(() -> start(true, "no-such-dir", true))
                .isInstanceOf(MasterDataInvalidException.class)
                .hasMessageContaining("no-such-dir");
        assertThat(store.insertCalls).isEmpty();
    }

    @Test
    void 폴더_설정이_비면_시작을_멈춘다() {
        assertThatThrownBy(() -> start(true, " ", true))
                .hasMessageContaining("MASTER_DATA_DIR");
    }

    @Test
    void 꺼져_있으면_폴더를_보지_않고_빈_기준정보로_뜬다() {
        MasterDataReader reader = start(false, "no-such-dir", true);

        assertThat(reader.findRows("zones.json")).isEmpty();
        assertThat(store.insertCalls).isEmpty();
    }
}
