package com.sfaas3.team3.masterdata.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sfaas3.team3.common.exception.ErrorResponse.SheetRowErrorDetail;
import com.sfaas3.team3.masterdata.domain.MasterDataSet;
import com.sfaas3.team3.masterdata.repository.InMemoryMasterDataVersionStore;
import com.sfaas3.team3.masterdata.repository.MasterDataFileReader;
import com.sfaas3.team3.masterdata.repository.MasterDataVersionConflictException;
import com.sfaas3.team3.masterdata.support.MasterDataFixture;
import com.sfaas3.team3.masterdata.support.XlsxTestFiles;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** C04 Excel 검증·반영. 검증은 읽기만 하고, 반영은 같은 검사를 다시 한 뒤 버전을 비교·교체한다. */
class MasterDataImportServiceTest {

    static final Instant STARTED = Instant.parse("2026-11-17T00:00:00Z");
    static final Instant NOW = Instant.parse("2026-11-17T01:15:30Z");

    MasterDataSet real;
    InMemoryMasterDataVersionStore store;
    List<Object> events = new ArrayList<>();
    MasterDataImportService service;
    byte[] exported;

    @BeforeEach
    void setUp() {
        MasterDataValidator validator = new MasterDataValidator(new MasterDataFileReader());
        real = validator.check(MasterDataFixture.REAL_DIR).data();
        store = new InMemoryMasterDataVersionStore(real, STARTED);
        service = new MasterDataImportService(new MasterDataWorkbookParser(), validator, store, events::add,
                Clock.fixed(NOW, ZoneOffset.UTC));
        exported = new MasterDataExportService(new MasterDataQueryService(store)).export();
    }

    /** 규칙에 맞게 바꾼 파일: AGV-B01 비고만 다르다 */
    byte[] changedFile() {
        return XlsxTestFiles.editSheet(exported, "agvs.json",
                XlsxTestFiles.replaceFirst(">Wi-Fi, MQTT, VDA 5050<", ">Wi-Fi, MQTT, VDA 5050 (바꿈)<"));
    }

    /** 규칙 위반: AGV-B01(엑셀 2행) 대기 스테이션이 없는 값. 앞에 빈 행을 넣어 실제로는 3행이다 */
    byte[] invalidFile() {
        byte[] bad = XlsxTestFiles.editSheet(exported, "agvs.json",
                XlsxTestFiles.replaceFirst(">ST-WAIT-B1<", ">ST-WAIT-X<"));
        return XlsxTestFiles.editSheet(bad, "agvs.json", XlsxTestFiles.insertBlankRowBefore(2));
    }

    // ---- 검증 ----

    @Test
    void 검증은_통과해도_실패해도_아무것도_바꾸지_않는다() {
        MasterDataImportService.Preview ok = service.preview(changedFile());
        MasterDataImportService.Preview bad = service.preview(invalidFile());

        assertThat(ok.ok()).isTrue();
        assertThat(ok.currentVersion()).isEqualTo(1);
        assertThat(ok.data().rows("agvs.json").getFirst()).containsEntry("comm", "Wi-Fi, MQTT, VDA 5050 (바꿈)");
        assertThat(bad.ok()).isFalse();
        assertThat(store.current().version()).isEqualTo(1);
        assertThat(store.current().data()).isSameAs(real);
        assertThat(store.findRows("agvs.json").getFirst()).containsEntry("comm", "Wi-Fi, MQTT, VDA 5050");
        assertThat(events).isEmpty();
    }

    @Test
    void 검증_오류는_시트_실제_Excel_행_번호_열_이유를_준다() {
        MasterDataImportService.Preview bad = service.preview(invalidFile());

        assertThat(bad.errors()).singleElement().satisfies(e -> {
            assertThat(e.file()).isEqualTo("agvs.json");
            assertThat(e.row()).isEqualTo(3);
            assertThat(e.field()).isEqualTo("home_station");
            assertThat(e.reason()).contains("ST-WAIT-X");
        });
    }

    @Test
    void 반영의_검증_실패는_검증과_같은_오류를_주고_아무것도_바꾸지_않는다() {
        List<SheetRowErrorDetail> previewErrors = service.preview(invalidFile()).errors().stream()
                .map(MasterDataImportInvalidException::detail).toList();

        assertThatThrownBy(() -> service.apply(invalidFile(), 1, 7L))
                .isInstanceOfSatisfying(MasterDataImportInvalidException.class, e -> {
                    assertThat(e.errors()).isEqualTo(previewErrors);
                    assertThat(e.errors().getFirst()).isEqualTo(new SheetRowErrorDetail("agvs", 3, "home_station",
                            previewErrors.getFirst().reason()));
                });
        assertThat(store.current().version()).isEqualTo(1);
        assertThat(events).isEmpty();
    }

    // ---- 반영 ----

    @Test
    void 반영하면_버전이_오르고_조회에_바로_보이고_변경_이벤트가_한_번_나간다() {
        long version = service.preview(changedFile()).currentVersion();

        MasterDataImportService.Applied applied = service.apply(changedFile(), version, 7L);

        assertThat(applied).isEqualTo(new MasterDataImportService.Applied(2, NOW, true));
        assertThat(store.current().version()).isEqualTo(2);
        assertThat(store.findRows("agvs.json").getFirst()).containsEntry("comm", "Wi-Fi, MQTT, VDA 5050 (바꿈)");
        assertThat(events).containsExactly(new MasterDataAppliedEvent(2, NOW));
    }

    @Test
    void 검증과_반영_사이에_다른_반영이_있으면_409이고_그_반영을_덮어쓰지_않는다() {
        long seen = service.preview(changedFile()).currentVersion();
        byte[] other = XlsxTestFiles.editSheet(exported, "agvs.json",
                XlsxTestFiles.replaceFirst(">Wi-Fi, MQTT, VDA 5050<", ">다른 사람<"));
        service.apply(other, seen, 8L); // 다른 관리자가 먼저

        assertThatThrownBy(() -> service.apply(changedFile(), seen, 7L))
                .isInstanceOfSatisfying(MasterDataVersionConflictException.class, e -> {
                    assertThat(e.expectedVersion()).isEqualTo(1);
                    assertThat(e.currentVersion()).isEqualTo(2);
                });
        assertThat(store.current().version()).isEqualTo(2);
        assertThat(store.findRows("agvs.json").getFirst()).containsEntry("comm", "다른 사람");
        assertThat(events).hasSize(1);
    }

    @Test
    void 같은_요청을_두_번_보내면_두_번째는_409이고_버전은_한_번만_오른다() {
        service.apply(changedFile(), 1, 7L);

        assertThatThrownBy(() -> service.apply(changedFile(), 1, 7L))
                .isInstanceOf(MasterDataVersionConflictException.class);
        assertThat(store.current().version()).isEqualTo(2);
        assertThat(events).hasSize(1);
    }

    @Test
    void 지금과_같은_내용을_반영하면_새_버전을_만들지_않고_알리지_않는다() {
        MasterDataImportService.Applied applied = service.apply(exported, 1, 7L);

        assertThat(applied).isEqualTo(new MasterDataImportService.Applied(1, STARTED, false));
        assertThat(store.current().data()).isSameAs(real);
        assertThat(events).isEmpty();
    }

    @Test
    void 버전이_다르면_같은_내용이어도_409다() {
        service.apply(changedFile(), 1, 7L);

        assertThatThrownBy(() -> service.apply(changedFile(), 1, 7L))
                .isInstanceOf(MasterDataVersionConflictException.class);
    }

    @Test
    void 기준정보가_적재되지_않은_상태_버전_0에서도_반영할_수_있다() {
        InMemoryMasterDataVersionStore empty = new InMemoryMasterDataVersionStore(null, STARTED);
        MasterDataImportService fresh = new MasterDataImportService(new MasterDataWorkbookParser(),
                new MasterDataValidator(new MasterDataFileReader()), empty, events::add, Clock.fixed(NOW, ZoneOffset.UTC));

        assertThat(fresh.preview(exported).currentVersion()).isZero();
        assertThat(fresh.apply(exported, 0, 7L).version()).isEqualTo(1);
        assertThat(empty.findRows("zones.json")).hasSize(19);
    }
}
