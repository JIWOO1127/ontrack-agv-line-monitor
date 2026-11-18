package com.sfaas3.team3.masterdata.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.sfaas3.team3.common.exception.BusinessException;
import com.sfaas3.team3.common.exception.ErrorCode;
import com.sfaas3.team3.masterdata.domain.MasterDataSet;
import com.sfaas3.team3.masterdata.repository.InMemoryMasterDataVersionStore;
import com.sfaas3.team3.masterdata.repository.MasterDataFileReader;
import com.sfaas3.team3.masterdata.repository.MasterDataVersionConflictException;
import com.sfaas3.team3.masterdata.service.AgvWorkLookup.ActiveTask;
import com.sfaas3.team3.masterdata.service.AgvWorkLookup.AgvWork;
import com.sfaas3.team3.masterdata.support.MasterDataFixture;
import com.sfaas3.team3.masterdata.support.XlsxTestFiles;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Excel 전체 반영도 행 삭제와 같은 삭제 보호를 받는다(우회 불가). 후보에서 없어진 설비·AGV ID를 지금 버전과 비교한다 */
class MasterDataImportDeletionGuardTest {

    static final Instant STARTED = Instant.parse("2026-11-17T00:00:00Z");
    static final Instant NOW = Instant.parse("2026-11-17T01:15:30Z");

    MasterDataSet real;
    InMemoryMasterDataVersionStore store;
    List<Object> events = new ArrayList<>();
    Map<String, AgvWork> work = new HashMap<>();
    MasterDataImportService service;
    byte[] exported;

    @BeforeEach
    void setUp() {
        MasterDataValidator validator = new MasterDataValidator(new MasterDataFileReader());
        real = validator.check(MasterDataFixture.REAL_DIR).data();
        store = new InMemoryMasterDataVersionStore(real, STARTED);
        service = new MasterDataImportService(new MasterDataWorkbookParser(), validator, store, events::add,
                Clock.fixed(NOW, ZoneOffset.UTC), new MasterDataDeletionGuard(id -> work.getOrDefault(id, AgvWork.IDLE)));
        exported = new MasterDataExportService(new MasterDataQueryService(store)).export();
    }

    byte[] without(byte[] xlsx, String file, String id) {
        return XlsxTestFiles.editSheet(xlsx, file, XlsxTestFiles.blankRowContaining(id));
    }

    void assertUnchanged() {
        assertThat(store.current().version()).isEqualTo(1);
        assertThat(store.current().data()).isSameAs(real);
        assertThat(events).isEmpty();
    }

    static void assertConflict(Throwable e, String... parts) {
        assertThat(e).isInstanceOfSatisfying(BusinessException.class, b -> {
            assertThat(b.errorCode()).isEqualTo(ErrorCode.CONFLICT);
            assertThat(b.getMessage()).contains(parts);
        });
    }

    @Test
    void 스테이션이_참조하는_설비를_Excel에서_지우면_409다() {
        Throwable e = catchThrowable(() -> service.apply(without(exported, "equipment.json", "S2-EQ1"), 1, 7L));

        assertConflict(e, "S2-EQ1", "[ST-S2-N]", "태그 0개");
        assertUnchanged();
    }

    @Test
    void 태그가_참조하는_설비를_Excel에서_지우면_409다() {
        Throwable e = catchThrowable(() -> service.apply(without(exported, "equipment.json", "S1-PLC1"), 1, 7L));

        assertConflict(e, "S1-PLC1", "태그 4개");
        assertUnchanged();
    }

    @Test
    void 같은_파일에서_참조도_함께_고치면_설비를_지울_수_있다() {
        byte[] file = without(exported, "equipment.json", "S2-EQ1");
        // 스테이션 ST-S2-N의 equip_id를 비운다(빈 칸 = null, 스테이션 설비는 없어도 된다)
        file = XlsxTestFiles.editSheet(file, "stations.json", XlsxTestFiles.replaceFirst(">S2-EQ1<", "><"));

        MasterDataImportService.Applied applied = service.apply(file, 1, 7L);

        assertThat(applied.version()).isEqualTo(2);
        assertThat(store.current().data().rows("equipment.json")).noneMatch(r -> "S2-EQ1".equals(r.get("equip_id")));
        assertThat(events).hasSize(1);
    }

    @Test
    void 작업_중인_AGV를_Excel에서_지우면_409이고_작업_ID와_상태를_알린다() {
        work.put("AGV-B03", new AgvWork(null, List.of(new ActiveTask("T-20", "BLOCKED"))));

        Throwable e = catchThrowable(() -> service.apply(without(exported, "agvs.json", "AGV-B03"), 1, 7L));

        assertConflict(e, "AGV-B03", "T-20(BLOCKED)");
        assertUnchanged();
    }

    @Test
    void remainingNodes가_양수인_AGV도_Excel에서_지울_수_없다() {
        work.put("AGV-P01", new AgvWork(2, List.of()));

        assertConflict(catchThrowable(() -> service.apply(without(exported, "agvs.json", "AGV-P01"), 1, 7L)),
                "AGV-P01", "남은 노드 2");
        assertUnchanged();
    }

    @Test
    void 작업하지_않는_AGV는_Excel에서_지울_수_있다() {
        work.put("AGV-B04", AgvWork.IDLE);

        assertThat(service.apply(without(exported, "agvs.json", "AGV-B04"), 1, 7L).version()).isEqualTo(2);
        assertThat(store.current().data().rows("agvs.json")).noneMatch(r -> "AGV-B04".equals(r.get("agv_id")));
    }

    @Test
    void 지우지_않은_AGV의_작업은_반영을_막지_않는다() {
        work.put("AGV-B01", new AgvWork(5, List.of(new ActiveTask("T-30", "IN_PROGRESS"))));
        byte[] changed = XlsxTestFiles.editSheet(exported, "agvs.json",
                XlsxTestFiles.replaceFirst(">Wi-Fi, MQTT, VDA 5050<", ">Wi-Fi, MQTT, VDA 5050 (바꿈)<"));

        assertThat(service.apply(changed, 1, 7L).changed()).isTrue();
    }

    @Test
    void 삭제가_든_파일도_If_Match가_틀리면_버전_충돌_409이고_아무것도_바꾸지_않는다() {
        assertThatThrownBy(() -> service.apply(without(exported, "agvs.json", "AGV-B04"), 5, 7L))
                .isInstanceOf(MasterDataVersionConflictException.class);
        assertUnchanged();
    }
}
