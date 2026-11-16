package com.sfaas3.team3.masterdata.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sfaas3.team3.masterdata.repository.InMemoryMasterDataStore;
import com.sfaas3.team3.masterdata.repository.MasterDataFileReader;
import com.sfaas3.team3.masterdata.support.MasterDataFixture;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MasterDataStartupServiceTest {

    @TempDir
    Path tempDir;

    InMemoryMasterDataStore store = new InMemoryMasterDataStore();
    MasterDataStartupService startup = new MasterDataStartupService(
            new MasterDataValidator(new MasterDataFileReader()), new MasterDataLoadService(store));

    @Test
    void 검사를_통과하면_적재한다() {
        startup.run(MasterDataFixture.REAL_DIR, true);

        assertThat(store.count()).isEqualTo(MasterDataLoadServiceTest.TOTAL_ROWS);
    }

    @Test
    void 적재를_끄면_검사만_한다() {
        startup.run(MasterDataFixture.REAL_DIR, false);

        assertThat(store.insertCalls).isEmpty();
    }

    @Test
    void 오류가_하나라도_있으면_적재하지_않고_시작을_멈춘다() {
        MasterDataFixture fixture = MasterDataFixture.copyOfReal(tempDir);
        fixture.editRow("edges.json", 19, row -> row.put("to_node", "D_NOWHERE")); // 20행 V0–V_S1: 어느 경로에도 안 쓰임

        assertThatThrownBy(() -> startup.run(fixture.dir(), true))
                .isInstanceOf(MasterDataInvalidException.class)
                .hasMessageContaining("1건")
                .satisfies(e -> assertThat(((MasterDataInvalidException) e).errors()).hasSize(1));
        assertThat(store.insertCalls).isEmpty();
    }

    @Test
    void 폴더가_없으면_찾은_절대_경로를_알려_준다() {
        Path missing = tempDir.resolve("no-such-dir");

        assertThatThrownBy(() -> startup.run(missing, true))
                .isInstanceOf(MasterDataInvalidException.class)
                .hasMessageContaining(missing.toAbsolutePath().toString());
        assertThat(store.insertCalls).isEmpty();
    }
}
