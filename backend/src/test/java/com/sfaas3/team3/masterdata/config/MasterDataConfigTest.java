package com.sfaas3.team3.masterdata.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sfaas3.team3.masterdata.repository.InMemoryMasterDataVersionStore;
import com.sfaas3.team3.masterdata.repository.MasterDataFileReader;
import com.sfaas3.team3.masterdata.repository.MasterDataReader;
import com.sfaas3.team3.masterdata.repository.MasterDataVersionStore;
import com.sfaas3.team3.masterdata.service.MasterDataInvalidException;
import com.sfaas3.team3.masterdata.service.MasterDataStartupService;
import com.sfaas3.team3.masterdata.service.MasterDataValidator;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 시작할 때 기준정보 준비와 저장소 선택(메모리 모드). 읽기 저장소 빈을 만들 때 검사·적재를 하므로,
 * 기준정보를 쓰는 빈(M8 등)은 항상 준비가 끝난 뒤에 만들어진다.
 * DB 모드(load-to-db=true)는 실제 PostgreSQL이 필요해 MasterDataVersionPostgresIntegrationTest가 본다.
 */
class MasterDataConfigTest {

    MasterDataStartupService service = new MasterDataStartupService(new MasterDataValidator(new MasterDataFileReader()));
    /** 메모리 모드에서는 쓰지 않는다. 쓰면 DataSource가 없어 실패한다 */
    JdbcTemplate noDb = new JdbcTemplate();

    MasterDataReader start(boolean enabled, String dir, boolean loadToDb) {
        return new MasterDataConfig().masterDataReader(new MasterDataProperties(enabled, dir, loadToDb, false), service, noDb);
    }

    @Test
    void 기본_경로_backend_기준_으로_검사를_통과하면_버전_1로_메모리에서_읽는다() {
        MasterDataReader reader = start(true, "../docs/design/master-data", false);

        assertThat(reader).isInstanceOf(InMemoryMasterDataVersionStore.class);
        assertThat(((MasterDataVersionStore) reader).current().version()).isEqualTo(1);
        assertThat(reader.findRows("zones.json")).hasSize(19);
        assertThat(reader.findRows("nodes.json").getFirst()).containsEntry("node_id", "N_W1");
    }

    @Test
    void 폴더가_틀리면_시작을_멈춘다() {
        assertThatThrownBy(() -> start(true, "no-such-dir", false))
                .isInstanceOf(MasterDataInvalidException.class)
                .hasMessageContaining("no-such-dir");
    }

    @Test
    void 폴더_설정이_비면_시작을_멈춘다() {
        assertThatThrownBy(() -> start(true, " ", false))
                .hasMessageContaining("MASTER_DATA_DIR");
    }

    @Test
    void 꺼져_있으면_폴더와_DB를_보지_않고_빈_기준정보_버전_0으로_뜬다() {
        MasterDataReader reader = start(false, "no-such-dir", true);

        assertThat(reader.findRows("zones.json")).isEmpty();
        assertThat(((MasterDataVersionStore) reader).current().version()).isZero();
    }

    @Test
    void 반영_저장소는_조회_저장소와_같은_객체다() {
        MasterDataReader reader = start(true, "../docs/design/master-data", false);

        assertThat(new MasterDataConfig().masterDataVersionStore(reader)).isSameAs(reader);
    }
}
