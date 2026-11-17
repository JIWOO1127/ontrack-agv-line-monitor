package com.sfaas3.team3.masterdata.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sfaas3.team3.masterdata.domain.MasterDataSheets;
import com.sfaas3.team3.masterdata.repository.MasterDataFileReader;
import com.sfaas3.team3.masterdata.support.MasterDataFixture;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 시작 JSON 검사. 적재(메모리·DB 버전 1)는 MasterDataConfig가 한다(MasterDataConfigTest, MasterDataVersionPostgresIntegrationTest). */
class MasterDataStartupServiceTest {

    @TempDir
    Path tempDir;

    MasterDataStartupService startup = new MasterDataStartupService(new MasterDataValidator(new MasterDataFileReader()));

    @Test
    void 검사를_통과하면_16개_시트를_돌려준다() {
        assertThat(startup.run(MasterDataFixture.REAL_DIR).files()).containsExactlyElementsOf(MasterDataSheets.fileNames());
    }

    @Test
    void 오류가_하나라도_있으면_시작을_멈춘다() {
        MasterDataFixture fixture = MasterDataFixture.copyOfReal(tempDir);
        fixture.editRow("edges.json", 19, row -> row.put("to_node", "D_NOWHERE")); // 20행 V0–V_S1: 어느 경로에도 안 쓰임

        assertThatThrownBy(() -> startup.run(fixture.dir()))
                .isInstanceOf(MasterDataInvalidException.class)
                .hasMessageContaining("1건")
                .satisfies(e -> assertThat(((MasterDataInvalidException) e).errors()).hasSize(1));
    }

    @Test
    void 폴더가_없으면_찾은_절대_경로를_알려_준다() {
        Path missing = tempDir.resolve("no-such-dir");

        assertThatThrownBy(() -> startup.run(missing))
                .isInstanceOf(MasterDataInvalidException.class)
                .hasMessageContaining(missing.toAbsolutePath().toString());
    }
}
