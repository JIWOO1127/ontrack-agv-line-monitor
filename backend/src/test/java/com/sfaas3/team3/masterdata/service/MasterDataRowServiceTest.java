package com.sfaas3.team3.masterdata.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.sfaas3.team3.common.exception.BusinessException;
import com.sfaas3.team3.common.exception.ErrorCode;
import com.sfaas3.team3.masterdata.domain.MasterDataSet;
import com.sfaas3.team3.masterdata.domain.MasterDataSource;
import com.sfaas3.team3.masterdata.repository.InMemoryMasterDataVersionStore;
import com.sfaas3.team3.masterdata.repository.MasterDataFileReader;
import com.sfaas3.team3.masterdata.repository.MasterDataVersionConflictException;
import com.sfaas3.team3.masterdata.service.AgvWorkLookup.ActiveTask;
import com.sfaas3.team3.masterdata.service.AgvWorkLookup.AgvWork;
import com.sfaas3.team3.masterdata.support.MasterDataFixture;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * 설비·AGV 행 삭제(master-data-admin.md 3.3·4장). 실제 기준정보로:
 * S2-EQ1 = 스테이션 ST-S2-N만 참조, S1-PLC1 = 태그 4개만 참조, IN-EQ1 = 참조 없음.
 */
class MasterDataRowServiceTest {

    static final Instant STARTED = Instant.parse("2026-11-17T00:00:00Z");
    static final Instant NOW = Instant.parse("2026-11-17T01:15:30Z");

    MasterDataSet real;
    InMemoryMasterDataVersionStore store;
    List<Object> events = new ArrayList<>();
    Map<String, AgvWork> work = new HashMap<>();
    MasterDataRowService service;

    @BeforeEach
    void setUp() {
        MasterDataValidator validator = new MasterDataValidator(new MasterDataFileReader());
        real = validator.check(MasterDataFixture.REAL_DIR).data();
        store = new InMemoryMasterDataVersionStore(real, STARTED);
        MasterDataDeletionGuard guard = new MasterDataDeletionGuard(id -> work.getOrDefault(id, AgvWork.IDLE));
        service = new MasterDataRowService(validator, store, guard, events::add, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    static List<Object> ids(MasterDataSet data, String file, String key) {
        return data.rows(file).stream().map(r -> r.get(key)).toList();
    }

    /** 막혔으면 버전·데이터·알림이 그대로 */
    void assertUnchanged() {
        assertThat(store.current().version()).isEqualTo(1);
        assertThat(store.current().data()).isSameAs(real);
        assertThat(events).isEmpty();
    }

    static void assertConflict(Throwable e, String... messageParts) {
        assertThat(e).isInstanceOfSatisfying(BusinessException.class, b -> {
            assertThat(b.errorCode()).isEqualTo(ErrorCode.CONFLICT);
            assertThat(b.getMessage()).contains(messageParts);
        });
    }

    // ---- 성공 ----

    @Test
    void 참조_없는_설비를_지우면_새_버전에서_그_행만_빠지고_알림이_한_번_나간다() {
        MasterDataRowService.Deleted deleted = service.delete("equipment", "IN-EQ1", 1, 7L);

        assertThat(deleted.version()).isEqualTo(2);
        assertThat(deleted.appliedAt()).isEqualTo(NOW);
        assertThat(store.current().source()).isEqualTo(MasterDataSource.EDIT);
        assertThat(store.current().appliedBy()).isEqualTo(7L);
        assertThat(ids(store.current().data(), "equipment.json", "equip_id")).doesNotContain("IN-EQ1")
                .hasSize(real.rows("equipment.json").size() - 1);
        assertThat(store.current().data().rows("stations.json")).isEqualTo(real.rows("stations.json"));
        assertThat(events).containsExactly(new MasterDataAppliedEvent(2, NOW));
    }

    @Test
    void 작업하지_않는_AGV를_지우면_새_버전이_된다() {
        work.put("AGV-B04", new AgvWork(0, List.of())); // 남은 노드 0, 진행 중 task 없음

        MasterDataRowService.Deleted deleted = service.delete("agvs", "AGV-B04", 1, 7L);

        assertThat(deleted.version()).isEqualTo(2);
        assertThat(ids(store.current().data(), "agvs.json", "agv_id")).doesNotContain("AGV-B04");
    }

    // ---- 설비 참조 ----

    @Test
    void 스테이션만_참조하는_설비는_409이고_스테이션_ID와_태그_수를_알린다() {
        Throwable e = catchThrowable(() -> service.delete("equipment", "S2-EQ1", 1, 7L));

        assertConflict(e, "S2-EQ1", "[ST-S2-N]", "태그 0개");
        assertUnchanged();
    }

    @Test
    void 태그만_참조하는_설비는_409이고_태그_수를_알린다() {
        Throwable e = catchThrowable(() -> service.delete("equipment", "S1-PLC1", 1, 7L));

        assertConflict(e, "S1-PLC1", "스테이션 없음", "태그 4개");
        assertUnchanged();
    }

    @Test
    void 스테이션_여러_개가_참조하면_모두_적는다() {
        Throwable e = catchThrowable(() -> service.delete("equipment", "CHA-EQ1", 1, 7L));

        assertConflict(e, "[ST-CHA-1, ST-CHA-2]");
        assertUnchanged();
    }

    // ---- AGV 작업 ----

    @Test
    void remainingNodes만_양수인_AGV는_409다() {
        work.put("AGV-B01", new AgvWork(3, List.of()));

        Throwable e = catchThrowable(() -> service.delete("agvs", "AGV-B01", 1, 7L));

        assertConflict(e, "AGV-B01", "남은 노드 3", "진행 중 작업 없음");
        assertUnchanged();
    }

    @Test
    void 진행_중_task나_배정된_BLOCKED_task가_있는_AGV는_409이고_작업_ID와_상태를_알린다() {
        work.put("AGV-B02", new AgvWork(null,
                List.of(new ActiveTask("T-10", "IN_PROGRESS"), new ActiveTask("T-11", "BLOCKED"))));

        Throwable e = catchThrowable(() -> service.delete("agvs", "AGV-B02", 1, 7L));

        assertConflict(e, "AGV-B02", "남은 노드 모름", "T-10(IN_PROGRESS)", "T-11(BLOCKED)");
        assertUnchanged();
    }

    // ---- 버전·없는 행 ----

    @Test
    void If_Match가_지금_버전과_다르면_409이고_아무것도_바꾸지_않는다() {
        assertThatThrownBy(() -> service.delete("equipment", "IN-EQ1", 0, 7L))
                .isInstanceOf(MasterDataVersionConflictException.class);
        assertThatThrownBy(() -> service.delete("equipment", "IN-EQ1", 2, 7L))
                .isInstanceOf(MasterDataVersionConflictException.class);
        assertUnchanged();
    }

    @Test
    void 같은_삭제를_두_번_보내면_두_번째는_409다() {
        service.delete("equipment", "IN-EQ1", 1, 7L);
        events.clear();

        assertThatThrownBy(() -> service.delete("equipment", "IN-EQ1", 1, 7L))
                .isInstanceOf(MasterDataVersionConflictException.class);
        assertThat(store.current().version()).isEqualTo(2);
        assertThat(events).isEmpty();
    }

    @Test
    void 없는_행이나_삭제를_열지_않은_시트는_404다() {
        Throwable missing = catchThrowable(() -> service.delete("agvs", "AGV-X99", 1, 7L));
        Throwable sheet = catchThrowable(() -> service.delete("zones", "IN", 1, 7L));
        Throwable blank = catchThrowable(() -> service.delete("agvs", " ", 1, 7L));

        for (Throwable e : List.of(missing, sheet, blank)) {
            assertThat(e).isInstanceOfSatisfying(BusinessException.class,
                    b -> assertThat(b.errorCode()).isEqualTo(ErrorCode.NOT_FOUND));
        }
        assertUnchanged();
    }

    @Test
    void 기준정보가_적재되지_않았으면_404다() {
        InMemoryMasterDataVersionStore empty = new InMemoryMasterDataVersionStore(null, STARTED);
        MasterDataRowService none = new MasterDataRowService(new MasterDataValidator(new MasterDataFileReader()), empty,
                new MasterDataDeletionGuard(AgvWorkLookup.NONE), events::add, Clock.fixed(NOW, ZoneOffset.UTC));

        assertThatThrownBy(() -> none.delete("agvs", "AGV-B01", 0, 7L)).isInstanceOfSatisfying(BusinessException.class,
                b -> assertThat(b.errorCode()).isEqualTo(ErrorCode.NOT_FOUND));
        assertThat(events).isEmpty();
    }
}
