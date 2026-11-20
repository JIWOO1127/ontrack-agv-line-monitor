package com.sfaas3.team3.alert.service;

import static com.sfaas3.team3.alert.support.AlertFixtures.T0;
import static com.sfaas3.team3.alert.support.AlertFixtures.agvState;
import static com.sfaas3.team3.alert.support.AlertFixtures.bf;
import static com.sfaas3.team3.alert.support.AlertFixtures.carArrived;
import static com.sfaas3.team3.alert.support.AlertFixtures.carInBf;
import static com.sfaas3.team3.alert.support.AlertFixtures.carWorking;
import static com.sfaas3.team3.alert.support.AlertFixtures.equipment;
import static com.sfaas3.team3.alert.support.AlertFixtures.idleAgv;
import static org.assertj.core.api.Assertions.assertThat;

import com.sfaas3.team3.alert.domain.AlertNote;
import com.sfaas3.team3.alert.domain.MarginState;
import com.sfaas3.team3.alert.support.AlertFixtures;
import com.sfaas3.team3.tracking.domain.EquipState;
import com.sfaas3.team3.tracking.domain.FmsTask;
import com.sfaas3.team3.tracking.domain.KitStock;
import com.sfaas3.team3.tracking.domain.LineCondition;
import com.sfaas3.team3.tracking.repository.InMemoryCurrentStateStore;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * 셀 키트 결품을 정지 권고 원인으로 (T3-93, docs/plan/T3-93.md).
 *
 * 장면: M5 차 → t_next 52초, 쉬는 AGV-B01이 BF까지 18초, BF 1칸 → T_full 176초.
 * BF 맨 앞은 CARGO(목적 셀 S2, 넘침 S4). S2에는 30초 전에 도착했지만 시작하지 않은 CARGO 차가 있다.
 * S4는 고장(S4-EQ1)이라 S2만 본다. S2 사이클 220초.
 */
class LineStopKitShortageTest {

    private static final Instant NOW = T0.plusSeconds(600);

    private InMemoryCurrentStateStore store;
    /** 이벤트를 받은 셀·키트 재고만 들어 있다. 없는 키 = 재고 값 없음 */
    private final Map<String, KitStock> stocks = new HashMap<>();
    private LineStopMarginCalculator calculator;

    @BeforeEach
    void setUp() {
        store = new InMemoryCurrentStateStore();
        AlertBook book = new AlertBook();
        KitStockSource kitStocks = (zone, kit) -> Optional.ofNullable(stocks.get(zone + "/" + kit));
        calculator = new LineStopMarginCalculator(store, AlertFixtures.master(), AlertFixtures.settings(),
                new AgvPositionEtaSource(store, AlertFixtures.master(), AlertFixtures.settings(), book), kitStocks);
    }

    /** S2 차는 도착만 했다(시작 안 함). S4는 고장 */
    private void scene() {
        carWorking(store, "PV5-261116-0010", "CARGO", "M5", NOW, 72);
        idleAgv(store, "AGV-B01", "D_WB");
        bf(store, LineCondition.RUN, 1);
        carInBf(store, "PV5-261116-0009", "CARGO", NOW, 30);
        carArrived(store, "PV5-261116-0008", "CARGO", "S2", NOW, 30);
        equipment(store, "S4-EQ1", EquipState.FAULT);
    }

    private void stock(String zone, String kit, int qty, int inbound) {
        stocks.put(zone + "/" + kit, new KitStock(zone, kit, qty, 8, 3, inbound, NOW.minusSeconds(60)));
    }

    /** 부품 AGV-P01이 S2로 키트를 싣고 오는 KIT_SUPPLY task. etaS = 키트 하역 도착까지 남은 초 */
    private void supply(String taskId, String status, int qty, Integer etaS, Instant ts) {
        store.putTask(new FmsTask(taskId, "KIT_SUPPLY", status, null, null, null, null, null, "ST-KT", "ST-S2-S",
                "KIT-S2", qty, "AGV-P01", etaS, null, 3, ts, ts, null));
    }

    private void supplyAgvOk() {
        agvState(store, "AGV-P01", "D_KT", "SUP-1", true, List.of(), 2, 1);
    }

    private List<AlertNote> kitNotes(MarginResult r) {
        return r.causes().stream().filter(n -> AlertNote.KIT_SHORTAGE.equals(n.code())).toList();
    }

    // ---- 정상 ----

    @Test
    void 재고가_충분하면_결품이_아니고_지금처럼_셀_사이클로_계산한다() {
        scene();
        stock("S2", "KIT-S2", 3, 0);

        MarginResult r = calculator.calculate(NOW).orElseThrow();

        assertThat(r.calc().etaCell()).isEqualTo(220); // 시작 전이라 사이클 전체
        assertThat(r.calc().state()).isEqualTo(MarginState.NUMBER);
        assertThat(kitNotes(r)).isEmpty();
        assertThat(r.causes()).extracting(AlertNote::code).contains(AlertNote.CELL_FULL);
    }

    @Test
    void 이미_시작한_차는_재고가_0이어도_결품이_아니다() {
        scene();
        carWorking(store, "PV5-261116-0008", "CARGO", "S2", NOW, 100); // 키트를 이미 썼다 → 남은 120
        stock("S2", "KIT-S2", 0, 0);

        MarginResult r = calculator.calculate(NOW).orElseThrow();

        assertThat(r.calc().etaCell()).isEqualTo(120);
        assertThat(kitNotes(r)).isEmpty();
    }

    // ---- 재고 값 없음 ----

    @Test
    void 키트_이벤트를_아직_못_받은_셀은_결품으로_보지_않고_셀_사이클로_계산한다() {
        scene(); // stocks에 S2가 없다 = 이벤트를 받은 적 없음

        MarginResult r = calculator.calculate(NOW).orElseThrow();

        assertThat(r.calc().etaCell()).isEqualTo(220);
        assertThat(r.calc().cellUnknown()).isFalse();
        assertThat(kitNotes(r)).isEmpty();
        assertThat(r.causes()).extracting(AlertNote::code).contains(AlertNote.CELL_FULL);
    }

    // ---- 결품: 공급 없음 ----

    @Test
    void 결품이고_공급_작업이_없으면_셀은_무한대이고_원인에_공급_작업_없음() {
        scene();
        stock("S2", "KIT-S2", 0, 0);

        MarginResult r = calculator.calculate(NOW).orElseThrow();

        assertThat(r.calc().etaCell()).isInfinite();
        assertThat(r.calc().state()).isEqualTo(MarginState.CANNOT_CLEAR); // 확정: 올 키트가 없다
        assertThat(kitNotes(r)).containsExactly(
                new AlertNote(AlertNote.KIT_SHORTAGE, "결품: S2 키트 0개, 공급 중 0개 · 공급 작업 없음"));
        assertThat(r.causes()).extracting(AlertNote::code).doesNotContain(AlertNote.CELL_FULL); // 만재로 보이지 않는다
    }

    @Test
    void 재고가_음수면_결품이고_공급량을_더해도_1개_미만이면_공급_없음과_같다() {
        scene();
        stock("S2", "KIT-S2", -2, 1);
        supplyAgvOk();
        supply("SUP-1", "TO_DROPOFF", 1, 40, NOW.minusSeconds(5)); // -2 + 1 = -1: 이것으로는 시작 못 한다

        MarginResult r = calculator.calculate(NOW).orElseThrow();

        assertThat(r.calc().etaCell()).isInfinite();
        assertThat(r.calc().state()).isEqualTo(MarginState.CANNOT_CLEAR);
        assertThat(kitNotes(r)).singleElement().extracting(AlertNote::message)
                .isEqualTo("결품: S2 키트 -2개, 공급 중 1개 · 공급 수량 부족");
    }

    // ---- 결품: 공급 중 ----

    @Test
    void 결품이고_부품_AGV가_오는_중이면_도착_예상에_셀_사이클을_더한다() {
        scene();
        stock("S2", "KIT-S2", 0, 5);
        supplyAgvOk();
        supply("SUP-1", "TO_DROPOFF", 5, 40, NOW.minusSeconds(5));

        MarginResult r = calculator.calculate(NOW).orElseThrow();

        assertThat(r.calc().etaCell()).isEqualTo(40 + 220); // 키트가 와야 시작하고, 시작 뒤 사이클만큼 더 있다 (D1)
        assertThat(r.calc().state()).isEqualTo(MarginState.NUMBER);
        assertThat(r.calc().margin()).isEqualTo(176 - 260);
        assertThat(kitNotes(r)).containsExactly(
                new AlertNote(AlertNote.KIT_SHORTAGE, "결품: S2 키트 0개, 공급 중 5개 · AGV-P01 도착 40초"));
        assertThat(r.causes().getFirst().code()).isEqualTo(AlertNote.KIT_SHORTAGE); // 여유를 가장 많이 깎았다
        assertThat(r.causes()).extracting(AlertNote::code).doesNotContain(AlertNote.CELL_FULL);
    }

    @Test
    void 재고가_음수여도_공급량이_충분한_작업의_도착_예상을_쓴다() {
        scene();
        stock("S2", "KIT-S2", -1, 4);
        supplyAgvOk();
        supply("SUP-1", "TO_DROPOFF", 1, 20, NOW.minusSeconds(5)); // -1 + 1 = 0: 아직 부족
        supply("SUP-2", "TO_DROPOFF", 3, 50, NOW.minusSeconds(5)); // 0 + 3 = 3: 이 작업이 와야 시작

        MarginResult r = calculator.calculate(NOW).orElseThrow();

        assertThat(r.calc().etaCell()).isEqualTo(50 + 220);
        assertThat(kitNotes(r)).singleElement().extracting(AlertNote::message)
                .isEqualTo("결품: S2 키트 -1개, 공급 중 4개 · AGV-P01 도착 50초");
    }

    @Test
    void 끝난_공급_작업과_다른_셀_다른_키트의_작업은_보지_않는다() {
        scene();
        stock("S2", "KIT-S2", 0, 0);
        supplyAgvOk();
        supply("SUP-DONE", "COMPLETED", 5, 0, NOW.minusSeconds(5));
        store.putTask(new FmsTask("SUP-S1", "KIT_SUPPLY", "TO_DROPOFF", null, null, null, null, null, "ST-KT",
                "ST-S1-S", "KIT-S1", 3, "AGV-P01", 10, null, 3, NOW, NOW, null));

        MarginResult r = calculator.calculate(NOW).orElseThrow();

        assertThat(r.calc().etaCell()).isInfinite();
        assertThat(kitNotes(r)).singleElement().extracting(AlertNote::message).asString().endsWith("공급 작업 없음");
    }

    // ---- 결품: 공급 작업은 있는데 도착 예상을 믿을 수 없음 → 판단 불가 (D2, #128 원칙) ----

    @Test
    void 공급_작업의_eta가_없으면_판단_불가() {
        scene();
        stock("S2", "KIT-S2", 0, 5);
        supplyAgvOk();
        supply("SUP-1", "TO_PICKUP", 5, null, NOW.minusSeconds(5));

        MarginResult r = calculator.calculate(NOW).orElseThrow();

        assertThat(r.calc().etaCell()).isInfinite();
        assertThat(r.calc().cellUnknown()).isTrue();
        assertThat(r.calc().state()).isEqualTo(MarginState.UNKNOWN);
        assertThat(kitNotes(r)).singleElement().extracting(AlertNote::message)
                .isEqualTo("결품: S2 키트 0개, 공급 중 5개 · AGV-P01 도착 확인 필요(값 없음)");
    }

    @Test
    void 공급_작업의_eta가_30초_넘게_오래됐으면_판단_불가() {
        scene();
        stock("S2", "KIT-S2", 0, 5);
        supplyAgvOk();
        supply("SUP-1", "TO_DROPOFF", 5, 40, NOW.minusSeconds(60));

        MarginResult r = calculator.calculate(NOW).orElseThrow();

        assertThat(r.calc().state()).isEqualTo(MarginState.UNKNOWN);
        assertThat(kitNotes(r).getFirst().message()).endsWith("AGV-P01 도착 확인 필요(60초 전 값)");
    }

    @Test
    void 부품_AGV가_통신_끊김이거나_상태를_모르면_판단_불가() {
        scene();
        stock("S2", "KIT-S2", 0, 5);
        supply("SUP-1", "TO_DROPOFF", 5, 40, NOW.minusSeconds(5));

        // AGV-P01 state를 받은 적 없음
        assertThat(calculator.calculate(NOW).orElseThrow().calc().state()).isEqualTo(MarginState.UNKNOWN);

        AlertFixtures.agv(store, "AGV-P01", "D_KT", "SUP-1", List.of(), 80, true); // 통신 끊김
        MarginResult r = calculator.calculate(NOW).orElseThrow();
        assertThat(r.calc().state()).isEqualTo(MarginState.UNKNOWN);
        assertThat(kitNotes(r).getFirst().message()).endsWith("AGV-P01 도착 확인 필요(통신 끊김)");
    }

    @Test
    void 막힌_공급_작업은_eta가_옛_값이라_판단_불가() {
        scene();
        stock("S2", "KIT-S2", 0, 5);
        supplyAgvOk();
        supply("SUP-1", "BLOCKED", 5, 40, NOW.minusSeconds(5)); // FMS는 BLOCKED에서 마지막 eta_s를 다시 낸다

        MarginResult r = calculator.calculate(NOW).orElseThrow();

        assertThat(r.calc().state()).isEqualTo(MarginState.UNKNOWN);
        assertThat(kitNotes(r).getFirst().message()).endsWith("AGV-P01 도착 확인 필요(BLOCKED)");
    }

    // ---- 넘침 셀 ----

    @Test
    void S4가_비어_있으면_S4로_받고_S2_결품은_원인과_대체_투입_근거로_남는다() {
        scene();
        store.putEquipment(com.sfaas3.team3.tracking.domain.EquipmentState.first("S4-EQ1", EquipState.RUN, null,
                null, T0, T0)); // S4 정상
        stock("S2", "KIT-S2", 0, 0);

        MarginResult r = calculator.calculate(NOW).orElseThrow();

        assertThat(r.calc().etaCell()).isZero();
        assertThat(r.calc().state()).isEqualTo(MarginState.NUMBER);
        assertThat(kitNotes(r)).hasSize(1);
        assertThat(r.actions()).contains(new AlertNote(AlertNote.USE_S4, "S4(유연 셀) 대체 투입"));
    }

    @Test
    void S4도_결품이면_대체_투입_불가_이유에_결품을_적는다() {
        scene();
        store.putEquipment(com.sfaas3.team3.tracking.domain.EquipmentState.first("S4-EQ1", EquipState.RUN, null,
                null, T0, T0));
        carArrived(store, "PV5-261116-0007", "CARGO", "S4", NOW, 10);
        stock("S2", "KIT-S2", 0, 0);
        stock("S4", "KIT-S2", 0, 0);

        MarginResult r = calculator.calculate(NOW).orElseThrow();

        assertThat(r.calc().etaCell()).isInfinite();
        assertThat(kitNotes(r)).extracting(AlertNote::message).containsExactly(
                "결품: S2 키트 0개, 공급 중 0개 · 공급 작업 없음",
                "결품: S4 키트 0개, 공급 중 0개 · 공급 작업 없음");
        assertThat(r.actions()).contains(new AlertNote(AlertNote.ACTION_UNAVAILABLE, "S4 대체 투입 불가: S4 키트 결품"));
    }

    // ---- 같은 입력 두 번 ----

    @Test
    void 같은_입력이면_두_번_계산해도_결과가_같다() {
        scene();
        stock("S2", "KIT-S2", 0, 5);
        supplyAgvOk();
        supply("SUP-1", "TO_DROPOFF", 5, 40, NOW.minusSeconds(5));

        MarginResult first = calculator.calculate(NOW).orElseThrow();
        MarginResult second = calculator.calculate(NOW).orElseThrow();

        assertThat(second).isEqualTo(first); // 원인 줄 순서까지 같다
    }
}
