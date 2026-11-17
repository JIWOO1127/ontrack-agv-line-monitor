package com.sfaas3.team3.masterdata.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sfaas3.team3.masterdata.domain.MasterDataChange;
import com.sfaas3.team3.masterdata.domain.MasterDataSet;
import com.sfaas3.team3.masterdata.domain.MasterDataSource;
import com.sfaas3.team3.masterdata.domain.MasterDataVersion;
import com.sfaas3.team3.masterdata.domain.SheetData;
import com.sfaas3.team3.masterdata.service.MasterDataValidator;
import com.sfaas3.team3.masterdata.support.MasterDataFixture;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * MasterDataVersionStore.apply 계약 — 모든 구현(메모리, JDBC, 앞으로 행 편집이 쓸 저장소)이 같은 버전 적용 규칙을 지키는지 본다.
 * <ol>
 *   <li>지금 버전 ≠ expectedVersion → 409(MasterDataVersionConflictException). 내용이 같아도, 미래 버전이어도</li>
 *   <li>버전·내용이 모두 같음 → 아무것도 쓰지 않고 지금 version·appliedAt, changed=false</li>
 *   <li>버전이 같고 내용이 다름 → version + 1, changed=true, 반영자·시각·출처 저장</li>
 *   <li>실패하면 아무것도 바뀌지 않음</li>
 * </ol>
 * 구현별 시험은 이 클래스를 상속해 저장소를 만드는 방법과 (JDBC면) 트랜잭션만 정한다.
 */
abstract class MasterDataVersionStoreContract {

    static final Instant STARTED = Instant.parse("2026-11-17T00:00:00Z");
    static final Instant NOW = Instant.parse("2026-11-17T01:00:00Z");

    static final MasterDataSet REAL =
            new MasterDataValidator(new MasterDataFileReader()).check(MasterDataFixture.REAL_DIR).data();

    MasterDataVersionStore store;

    /** @param initial null이면 비어 있는 저장소(버전 0), 아니면 STARTED에 적재한 버전 1(FILE) */
    abstract MasterDataVersionStore newStore(MasterDataSet initial);

    /** apply를 부르는 쪽의 트랜잭션. 메모리는 그대로 부르고, JDBC는 트랜잭션 안에서 부른다 */
    <T> T inTx(Supplier<T> work) {
        return work.get();
    }

    @BeforeEach
    void createStore() {
        store = newStore(REAL);
    }

    MasterDataVersionStore.Applied apply(long expected, MasterDataSet data) {
        return inTx(() -> store.apply(new MasterDataChange(expected, data, NOW, MasterDataSource.EDIT, null, null)));
    }

    /** REAL과 AGV-B01 comm만 다른 사본(다른 객체) */
    static MasterDataSet withComm(String comm) {
        Map<String, SheetData> sheets = new LinkedHashMap<>();
        for (String file : REAL.files()) {
            SheetData s = REAL.sheet(file);
            if (file.equals("agvs.json")) {
                List<Map<String, Object>> rows = new ArrayList<>(s.rows());
                Map<String, Object> first = new LinkedHashMap<>(rows.getFirst());
                first.put("comm", comm);
                rows.set(0, first);
                s = new SheetData(file, s.sheet(), s.columns(), rows);
            }
            sheets.put(file, s);
        }
        return new MasterDataSet(sheets);
    }

    static String firstComm(MasterDataVersion v) {
        return (String) v.data().rows("agvs.json").getFirst().get("comm");
    }

    static final String REAL_COMM = (String) REAL.rows("agvs.json").getFirst().get("comm");

    @Test
    void 버전이_같고_내용이_다르면_버전을_1_올리고_반영자_시각_출처를_남긴다() {
        MasterDataVersionStore.Applied r = apply(1, withComm("바뀜"));

        assertThat(r.changed()).isTrue();
        assertThat(r.version().version()).isEqualTo(2);
        assertThat(r.version().appliedAt()).isEqualTo(NOW);
        assertThat(r.version().source()).isEqualTo(MasterDataSource.EDIT);
        MasterDataVersion now = store.current();
        assertThat(now.version()).isEqualTo(2);
        assertThat(now.appliedAt()).isEqualTo(NOW);
        assertThat(now.source()).isEqualTo(MasterDataSource.EDIT);
        assertThat(firstComm(now)).isEqualTo("바뀜");
        assertThat(((MasterDataReader) store).findRows("agvs.json").getFirst()).containsEntry("comm", "바뀜");
    }

    @Test
    void 버전과_내용이_모두_같으면_쓰지_않고_기존_version_applied_at으로_changed_false() {
        MasterDataVersionStore.Applied r = apply(1, withComm(REAL_COMM)); // 다른 객체지만 같은 행

        assertThat(r.changed()).isFalse();
        assertThat(r.version().version()).isEqualTo(1);
        assertThat(r.version().appliedAt()).isEqualTo(STARTED);
        assertThat(r.version().source()).isEqualTo(MasterDataSource.FILE);
        assertThat(store.current().version()).isEqualTo(1);
        assertThat(store.current().appliedAt()).isEqualTo(STARTED);
    }

    @Test
    void 버전이_다르면_옛_버전이든_미래_버전이든_내용이_같든_다르든_409이고_그대로다() {
        apply(1, withComm("버전 2"));

        for (long wrong : new long[] {0, 1, 3, 99}) {
            for (MasterDataSet data : List.of(withComm("버전 2"), REAL, withComm("또 바뀜"))) {
                assertThatThrownBy(() -> apply(wrong, data))
                        .as("If-Match " + wrong)
                        .isInstanceOfSatisfying(MasterDataVersionConflictException.class, e -> {
                            assertThat(e.expectedVersion()).isEqualTo(wrong);
                            assertThat(e.currentVersion()).isEqualTo(2);
                        });
            }
        }
        assertThat(store.current().version()).isEqualTo(2);
        assertThat(store.current().appliedAt()).isEqualTo(NOW);
        assertThat(firstComm(store.current())).isEqualTo("버전 2");
    }

    @Test
    void 적용한_내용을_새_버전으로_다시_보내면_changed_false이고_버전이_늘지_않는다() {
        apply(1, withComm("한 번만"));

        MasterDataVersionStore.Applied again = apply(2, withComm("한 번만"));

        assertThat(again.changed()).isFalse();
        assertThat(again.version().version()).isEqualTo(2);
        assertThat(again.version().appliedAt()).isEqualTo(NOW);
        assertThat(store.current().version()).isEqualTo(2);
    }

    @Test
    void 비어_있는_저장소_버전_0에서는_If_Match_0으로_버전_1이_된다() {
        store = newStore(null);
        assertThat(store.current().version()).isZero();

        assertThatThrownBy(() -> apply(1, REAL)).isInstanceOf(MasterDataVersionConflictException.class);
        MasterDataVersionStore.Applied r = apply(0, REAL);

        assertThat(r.changed()).isTrue();
        assertThat(r.version().version()).isEqualTo(1);
        assertThat(store.current().data().rows("zones.json")).isEqualTo(REAL.rows("zones.json"));
    }
}
