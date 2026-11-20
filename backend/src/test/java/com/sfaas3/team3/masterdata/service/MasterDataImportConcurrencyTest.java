package com.sfaas3.team3.masterdata.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sfaas3.team3.masterdata.domain.MasterDataChange;
import com.sfaas3.team3.masterdata.domain.MasterDataError;
import com.sfaas3.team3.masterdata.domain.MasterDataSet;
import com.sfaas3.team3.masterdata.domain.MasterDataVersion;
import com.sfaas3.team3.masterdata.domain.RowNumbers;
import com.sfaas3.team3.masterdata.repository.InMemoryMasterDataVersionStore;
import com.sfaas3.team3.masterdata.repository.MasterDataFileReader;
import com.sfaas3.team3.masterdata.repository.MasterDataVersionConflictException;
import com.sfaas3.team3.masterdata.repository.MasterDataVersionStore;
import com.sfaas3.team3.masterdata.support.MasterDataFixture;
import com.sfaas3.team3.masterdata.support.XlsxTestFiles;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * 반영의 버전 적용 규칙이 저장소의 원자적 연산 하나에만 있는지 본다. 타이밍(sleep)에 기대지 않는다:
 * "검증 도중"은 검사기 안의 훅으로, "동시에"는 모든 요청이 검증을 마친 뒤 배리어에서 함께 출발하는 것으로 만든다.
 * 동시 시험은 순서에 따라 이기는 쪽이 달라도 항상 성립해야 하는 결과만 확인한다.
 */
class MasterDataImportConcurrencyTest {

    static final Instant STARTED = Instant.parse("2026-11-17T00:00:00Z");
    static final Instant NOW = Instant.parse("2026-11-17T01:15:30Z");

    MasterDataSet real;
    InMemoryMasterDataVersionStore memory;
    CountingStore store;
    HookedValidator validator;
    List<Object> events = new CopyOnWriteArrayList<>();
    MasterDataImportService service;
    byte[] exported;
    ExecutorService pool = Executors.newFixedThreadPool(4);

    /** 검사(check)가 끝난 직후 훅을 부르는 검사기. 훅이 없으면 원래 검사기와 같다 */
    static class HookedValidator extends MasterDataValidator {
        final AtomicReference<Runnable> afterCheck = new AtomicReference<>();

        HookedValidator() {
            super(new MasterDataFileReader());
        }

        @Override
        public MasterDataCheck check(MasterDataSet data, List<MasterDataError> readErrors, RowNumbers rowNumbers) {
            MasterDataCheck result = super.check(data, readErrors, rowNumbers);
            Runnable hook = afterCheck.get();
            if (hook != null) {
                hook.run();
            }
            return result;
        }
    }

    /** apply 호출 수를 센다. 판정은 그대로 진짜 메모리 저장소가 한다 */
    static class CountingStore implements MasterDataVersionStore {
        final MasterDataVersionStore delegate;
        final AtomicInteger applyCalls = new AtomicInteger();

        CountingStore(MasterDataVersionStore delegate) {
            this.delegate = delegate;
        }

        @Override
        public MasterDataVersion current() {
            return delegate.current();
        }

        @Override
        public Applied apply(MasterDataChange change) {
            applyCalls.incrementAndGet();
            return delegate.apply(change);
        }
    }

    @BeforeEach
    void setUp() {
        validator = new HookedValidator();
        real = validator.check(MasterDataFixture.REAL_DIR).data();
        memory = new InMemoryMasterDataVersionStore(real, STARTED);
        store = new CountingStore(memory);
        service = new MasterDataImportService(new MasterDataWorkbookParser(), validator, store, events::add,
                Clock.fixed(NOW, ZoneOffset.UTC));
        exported = new MasterDataExportService(new MasterDataQueryService(memory)).export();
    }

    @AfterEach
    void tearDown() {
        pool.shutdownNow();
    }

    byte[] withComm(String text) {
        return XlsxTestFiles.editSheet(exported, "agvs.json",
                XlsxTestFiles.replaceFirst(">Wi-Fi, MQTT, VDA 5050<", ">" + text + "<"));
    }

    String firstAgvComm() {
        return (String) memory.current().data().rows("agvs.json").getFirst().get("comm");
    }

    // ---- 재현: 같은 내용 요청을 검증하는 사이 다른 반영이 먼저 됨 ----

    /**
     * 버전 1과 같은 내용(exported)을 If-Match 1로 반영하는데, 그 파일을 검증하는 도중 다른 관리자가 버전 2를 적용한다.
     * 옛 구현(검증 전에 읽은 스냅샷으로 같은 내용을 판정)은 여기서 changed=false·version 1을 돌려줬다. 지금 버전은 2이므로 409여야 한다.
     */
    @Test
    void 같은_내용을_검증하는_도중_다른_반영이_먼저_되면_옛_If_Match는_409다() {
        validator.afterCheck.set(() -> {
            validator.afterCheck.set(null); // 한 번만. 아래 반영 자신의 검사에서는 다시 부르지 않는다
            service.apply(withComm("먼저 반영"), 1, 8L);
        });

        assertThatThrownBy(() -> service.apply(exported, 1, 7L))
                .isInstanceOfSatisfying(MasterDataVersionConflictException.class, e -> {
                    assertThat(e.expectedVersion()).isEqualTo(1);
                    assertThat(e.currentVersion()).isEqualTo(2);
                });
        assertThat(memory.current().version()).isEqualTo(2);
        assertThat(firstAgvComm()).isEqualTo("먼저 반영");
        assertThat(events).containsExactly(new MasterDataAppliedEvent(2, NOW));
    }

    @Test
    void 지금_버전과_내용이_모두_같으면_기존_version_applied_at으로_changed_false이고_알리지_않는다() {
        MasterDataImportService.Applied applied = service.apply(exported, 1, 7L);

        assertThat(applied).isEqualTo(new MasterDataImportService.Applied(1, STARTED, false));
        assertThat(memory.current().data()).isSameAs(real);
        assertThat(store.applyCalls).hasValue(1); // 같은 내용 판정도 저장소의 원자적 연산 안에서 했다
        assertThat(events).isEmpty();
    }

    // ---- 같은 버전으로 두 요청 ----

    @Test
    void 같은_버전으로_다른_내용_두_건이_동시에_오면_하나만_적용되고_하나는_409다() throws Exception {
        CyclicBarrier bothChecked = new CyclicBarrier(2);
        validator.afterCheck.set(() -> await(bothChecked)); // 둘 다 검증을 마친 뒤 함께 저장소로 간다

        Future<Object> a = pool.submit(() -> outcome(() -> service.apply(withComm("A"), 1, 7L)));
        Future<Object> b = pool.submit(() -> outcome(() -> service.apply(withComm("B"), 1, 8L)));
        List<Object> results = List.of(a.get(30, TimeUnit.SECONDS), b.get(30, TimeUnit.SECONDS));

        assertThat(results).filteredOn(r -> r instanceof MasterDataImportService.Applied)
                .singleElement().isEqualTo(new MasterDataImportService.Applied(2, NOW, true));
        assertThat(results).filteredOn(r -> r instanceof MasterDataVersionConflictException).hasSize(1);
        assertThat(memory.current().version()).isEqualTo(2);
        String winner = results.get(0) instanceof MasterDataImportService.Applied ? "A" : "B";
        assertThat(firstAgvComm()).isEqualTo(winner); // 진 요청이 이긴 요청을 덮어쓰지 않았다
        assertThat(events).containsExactly(new MasterDataAppliedEvent(2, NOW));
    }

    /**
     * 같은 버전 1로 "지금과 같은 내용"과 "바뀐 내용"이 함께 온다. 어느 쪽이 먼저 저장소에 닿든
     * 바뀐 내용은 항상 버전 2로 적용되고, 같은 내용 요청은 (먼저면) changed=false·버전 1, (나중이면) 409 중 하나다.
     * 버전 2가 된 뒤에 changed=false를 받는 일은 없다.
     */
    @Test
    void 같은_버전으로_같은_내용과_바뀐_내용이_동시에_오면_순서와_관계없이_규칙이_지켜진다() throws Exception {
        CyclicBarrier bothChecked = new CyclicBarrier(2);
        validator.afterCheck.set(() -> await(bothChecked));

        Future<Object> same = pool.submit(() -> outcome(() -> service.apply(exported, 1, 7L)));
        Future<Object> changed = pool.submit(() -> outcome(() -> service.apply(withComm("바뀜"), 1, 8L)));
        Object sameResult = same.get(30, TimeUnit.SECONDS);

        assertThat(changed.get(30, TimeUnit.SECONDS)).isEqualTo(new MasterDataImportService.Applied(2, NOW, true));
        if (sameResult instanceof MasterDataImportService.Applied applied) {
            assertThat(applied).isEqualTo(new MasterDataImportService.Applied(1, STARTED, false));
        } else {
            assertThat(sameResult).isInstanceOfSatisfying(MasterDataVersionConflictException.class,
                    e -> assertThat(e.currentVersion()).isEqualTo(2));
        }
        assertThat(memory.current().version()).isEqualTo(2);
        assertThat(firstAgvComm()).isEqualTo("바뀜");
        assertThat(events).containsExactly(new MasterDataAppliedEvent(2, NOW));
    }

    // ---- 검증 실패·dry-run은 저장소에 쓰기를 요청하지 않는다 ----

    @Test
    void 반영의_검증이_실패하면_저장소_apply를_부르지_않고_데이터_버전_알림이_그대로다() {
        byte[] invalid = XlsxTestFiles.editSheet(exported, "agvs.json",
                XlsxTestFiles.replaceFirst(">ST-WAIT-B1<", ">ST-WAIT-X<"));

        assertThatThrownBy(() -> service.apply(invalid, 1, 7L)).isInstanceOf(MasterDataImportInvalidException.class);

        assertThat(store.applyCalls).hasValue(0);
        assertThat(memory.current().version()).isEqualTo(1);
        assertThat(memory.current().data()).isSameAs(real);
        assertThat(events).isEmpty();
    }

    @Test
    void dry_run은_통과해도_실패해도_저장소_apply를_부르지_않고_시트_오류_경고_current_version을_준다() {
        byte[] invalid = XlsxTestFiles.editSheet(exported, "agvs.json",
                XlsxTestFiles.replaceFirst(">ST-WAIT-B1<", ">ST-WAIT-X<"));

        MasterDataImportService.Preview ok = service.preview(withComm("미리보기"));
        MasterDataImportService.Preview bad = service.preview(invalid);

        assertThat(ok.ok()).isTrue();
        assertThat(ok.errors()).isEmpty();
        assertThat(ok.warnings()).isNotNull();
        assertThat(ok.currentVersion()).isEqualTo(1);
        assertThat(ok.data().files()).hasSize(16);
        assertThat(bad.ok()).isFalse();
        assertThat(bad.errors()).isNotEmpty();
        assertThat(bad.currentVersion()).isEqualTo(1);
        assertThat(store.applyCalls).hasValue(0);
        assertThat(memory.current().data()).isSameAs(real);
        assertThat(events).isEmpty();
    }

    private static Object outcome(java.util.function.Supplier<Object> call) {
        try {
            return call.get();
        } catch (RuntimeException e) {
            return e;
        }
    }

    private static void await(CyclicBarrier barrier) {
        try {
            barrier.await(30, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new IllegalStateException("배리어 대기 실패", e);
        }
    }
}
