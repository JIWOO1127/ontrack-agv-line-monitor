package com.sfaas3.team3.alert.service;

import static com.sfaas3.team3.alert.support.AlertFixtures.T0;
import static com.sfaas3.team3.alert.support.AlertFixtures.agvState;
import static com.sfaas3.team3.alert.support.AlertFixtures.bf;
import static com.sfaas3.team3.alert.support.AlertFixtures.busyAgv;
import static com.sfaas3.team3.alert.support.AlertFixtures.carArrived;
import static com.sfaas3.team3.alert.support.AlertFixtures.carInBf;
import static com.sfaas3.team3.alert.support.AlertFixtures.carWorking;
import static com.sfaas3.team3.alert.support.AlertFixtures.equipment;
import static com.sfaas3.team3.alert.support.AlertFixtures.idleAgv;
import static org.assertj.core.api.Assertions.assertThat;

import com.sfaas3.team3.alert.domain.Alert;
import com.sfaas3.team3.alert.domain.AlertLevel;
import com.sfaas3.team3.alert.domain.AlertNote;
import com.sfaas3.team3.alert.domain.LineStopCause;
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
 * 정지 위험 결정 원인 primary_cause (T3-100, docs/plan/T3-100.md §1).
 * T_clear를 정한 쪽: etaCell ≥ etaAgv → 셀 쪽, 아니면 AGV 쪽. causes 첫 줄은 결정 원인과 같은 쪽이어야 한다.
 *
 * 장면 기본: M5 차 → t_next 52초, 택트 124초. 거리: D_WB 18초, D_S1 94초, D_S2 78초, D_Q1 28초.
 * 차체 AGV는 B01~B04 넷. BF 픽업 담당 ETA(BfPickupEtaSource)를 먼저 보고 없으면 쉬는 AGV 위치(운영과 같은 조립).
 */
class LineStopPrimaryCauseTest {

    private static final Instant NOW = T0.plusSeconds(600);

    private InMemoryCurrentStateStore store;
    private AlertBook book;
    private final Map<String, KitStock> stocks = new HashMap<>();
    private LineStopMarginCalculator calculator;

    @BeforeEach
    void setUp() {
        store = new InMemoryCurrentStateStore();
        book = new AlertBook();
        KitStockSource kitStocks = (zone, kit) -> Optional.ofNullable(stocks.get(zone + "/" + kit));
        EtaSource eta = new BfPickupEtaSource(store, AlertFixtures.master(), book,
                new AgvPositionEtaSource(store, AlertFixtures.master(), AlertFixtures.settings(), book),
                BfPickupEtaSource.DEFAULT_STALE_AFTER);
        calculator = new LineStopMarginCalculator(store, AlertFixtures.master(), AlertFixtures.settings(), eta,
                kitStocks);
        carWorking(store, "PV5-261116-0010", "CARGO", "M5", NOW, 72);
    }

    private MarginResult calculate() {
        return calculator.calculate(NOW).orElseThrow();
    }

    /** 결정 원인과 causes 첫 줄이 같은 쪽인지 함께 본다 */
    private static void assertPrimary(MarginResult r, LineStopCause cause, String firstCode) {
        assertThat(r.calc().primaryCause()).isEqualTo(cause);
        assertThat(r.causes().getFirst().code()).isEqualTo(firstCode);
    }

    /** BF 맨 앞 CARGO(목적 셀 S2, 넘침 S4) */
    private void frontCargo() {
        bf(store, LineCondition.RUN, 1);
        carInBf(store, "PV5-261116-0009", "CARGO", NOW, 30);
    }

    private void allBodyAgvsBusy() {
        busyAgv(store, "AGV-B01", "D_S1");
        busyAgv(store, "AGV-B02", "D_S1");
        busyAgv(store, "AGV-B03", "D_S1");
        busyAgv(store, "AGV-B04", "D_S1");
    }

    private void stalled(String agvId) {
        book.put(Alert.open(AgvStallJudge.key(agvId), AlertLevel.WARNING,
                List.of(new AlertNote("AGV_STALLED", agvId + " 진행 없음")),
                List.of(new AlertNote(AlertNote.CALL_FMS, "FMS 담당 호출: " + agvId)), T0, T0.plusSeconds(20))
                .withId(1));
    }

    /** agvId가 BF 픽업을 맡은 BODY_TRANSFER task. pickupEtaS = BF 슬롯 해제까지 남은 초 */
    private void pickup(String agvId, Integer pickupEtaS) {
        store.putTask(new FmsTask("T-" + agvId, "BODY_TRANSFER", "TO_PICKUP", "PV5-261116-0009", "PLAN-261116-01",
                9, "CARGO", 1, "ST-BF-OUT", "ST-S2-N", null, null, agvId, 90, null, 2, NOW.minusSeconds(3),
                NOW.minusSeconds(3), pickupEtaS));
    }

    private void stock(String zone, String kit, int qty) {
        stocks.put(zone + "/" + kit, new KitStock(zone, kit, qty, 8, 3, 0, NOW.minusSeconds(60)));
    }

    // ---- 셀 쪽 ----

    @Test
    void 목적_셀_작업_중이_T_clear를_정하면_CELL_FULL() {
        idleAgv(store, "AGV-B01", "D_WB"); // 18초
        frontCargo();
        carWorking(store, "PV5-261116-0007", "CARGO", "S2", NOW, 100); // 남은 120
        equipment(store, "S4-EQ2", EquipState.FAULT);

        assertPrimary(calculate(), LineStopCause.CELL_FULL, AlertNote.CELL_FULL);
    }

    @Test
    void 목적_셀이_모두_고장이면_CELL_FAULT() {
        idleAgv(store, "AGV-B01", "D_WB");
        frontCargo();
        equipment(store, "S2-EQ2", EquipState.FAULT);
        equipment(store, "S4-EQ1", EquipState.COMM_LOST);

        assertPrimary(calculate(), LineStopCause.CELL_FAULT, AlertNote.CELL_FAULT);
    }

    @Test
    void 고른_셀이_결품이고_공급이_오고_있으면_KIT_SHORTAGE() {
        idleAgv(store, "AGV-B01", "D_WB");
        frontCargo();
        carArrived(store, "PV5-261116-0008", "CARGO", "S2", NOW, 30);
        equipment(store, "S4-EQ1", EquipState.FAULT);
        stock("S2", "KIT-S2", 0);
        agvState(store, "AGV-P01", "D_KT", "SUP-1", true, List.of(), 2, 1);
        store.putTask(new FmsTask("SUP-1", "KIT_SUPPLY", "TO_DROPOFF", null, null, null, null, null, "ST-KT",
                "ST-S2-S", "KIT-S2", 5, "AGV-P01", 40, null, 3, NOW.minusSeconds(5), NOW.minusSeconds(5), null));

        MarginResult r = calculate();

        assertThat(r.calc().etaCell()).isEqualTo(40 + 220);
        assertPrimary(r, LineStopCause.KIT_SHORTAGE, AlertNote.KIT_SHORTAGE);
    }

    @Test
    void 목적_셀이_모두_결품이고_공급이_없으면_KIT_SHORTAGE() {
        idleAgv(store, "AGV-B01", "D_WB");
        frontCargo();
        carArrived(store, "PV5-261116-0008", "CARGO", "S2", NOW, 30);
        carArrived(store, "PV5-261116-0007", "CARGO", "S4", NOW, 30); // S4도 CARGO 키트(KIT-S2)를 기다린다
        stock("S2", "KIT-S2", 0);
        stock("S4", "KIT-S2", 0);

        MarginResult r = calculate();

        assertThat(r.calc().etaCell()).isInfinite();
        assertPrimary(r, LineStopCause.KIT_SHORTAGE, AlertNote.KIT_SHORTAGE);
    }

    // ---- 같은 값이면 셀 쪽 (etaCell ≥ etaAgv) ----

    @Test
    void 셀_시간과_AGV_시간이_같으면_셀_쪽이_결정_원인이고_첫_줄도_셀() {
        idleAgv(store, "AGV-B01", "D_WB"); // 18초
        frontCargo();
        carWorking(store, "PV5-261116-0007", "CARGO", "S2", NOW, 202); // 220 − 202 = 18초
        equipment(store, "S4-EQ1", EquipState.FAULT);

        MarginResult r = calculate();

        assertThat(r.calc().etaCell()).isEqualTo(r.calc().etaAgv());
        assertPrimary(r, LineStopCause.CELL_FULL, AlertNote.CELL_FULL);
    }

    @Test
    void 셀과_AGV가_모두_무한대여도_셀_쪽이_결정_원인이고_첫_줄도_셀() {
        allBodyAgvsBusy();
        frontCargo();
        equipment(store, "S2-EQ1", EquipState.FAULT);
        equipment(store, "S4-EQ1", EquipState.FAULT);

        MarginResult r = calculate();

        assertThat(r.calc().etaAgv()).isInfinite();
        assertThat(r.calc().etaCell()).isInfinite();
        assertPrimary(r, LineStopCause.CELL_FAULT, AlertNote.CELL_FAULT);
    }

    // ---- AGV 쪽 ----

    @Test
    void 쉬는_AGV가_멀면_AGV_SHORTAGE() {
        idleAgv(store, "AGV-B01", "D_S1"); // 94초
        bf(store, LineCondition.RUN, 2); // BF에 차 기록이 없으니 셀 0초

        MarginResult r = calculate();

        assertThat(r.calc().etaAgv()).isEqualTo(94);
        assertPrimary(r, LineStopCause.AGV_SHORTAGE, AlertNote.BODY_AGV_SHORTAGE);
    }

    @Test
    void 차체_AGV가_모두_작업_중이면_무한대_확정이고_AGV_SHORTAGE() {
        allBodyAgvsBusy();
        bf(store, LineCondition.RUN, 1);

        MarginResult r = calculate();

        assertThat(r.calc().state()).isEqualTo(MarginState.CANNOT_CLEAR);
        assertPrimary(r, LineStopCause.AGV_SHORTAGE, AlertNote.BODY_AGV_SHORTAGE);
    }

    @Test
    void 쉬는_AGV가_진행_없음으로_빠져_무한대면_AGV_STALLED() {
        busyAgv(store, "AGV-B01", "D_S1");
        busyAgv(store, "AGV-B02", "D_S1");
        busyAgv(store, "AGV-B03", "D_S1");
        idleAgv(store, "AGV-B04", "D_Q1"); // 모양은 쉬는 AGV지만 진행 없음
        stalled("AGV-B04");
        bf(store, LineCondition.RUN, 1);

        MarginResult r = calculate();

        assertThat(r.calc().etaAgv()).isInfinite();
        assertPrimary(r, LineStopCause.AGV_STALLED, AlertNote.BODY_AGV_SHORTAGE);
    }

    @Test
    void 담당_AGV가_진행_없음이라_먼_AGV로_대체되면_유한이어도_AGV_STALLED() {
        agvState(store, "AGV-B02", "D_S2", "T-AGV-B02", false, List.of(), 2, 1);
        stalled("AGV-B02");
        pickup("AGV-B02", 20);
        idleAgv(store, "AGV-B01", "D_S1"); // 대체: 94초
        busyAgv(store, "AGV-B03", "D_S1");
        busyAgv(store, "AGV-B04", "D_S1");
        bf(store, LineCondition.RUN, 1);

        MarginResult r = calculate();

        assertThat(r.calc().etaAgv()).isEqualTo(94);
        assertPrimary(r, LineStopCause.AGV_STALLED, AlertNote.BODY_AGV_SHORTAGE);
    }

    @Test
    void 담당_AGV가_통신_끊김이라_먼_AGV로_대체되면_AGV_COMM_LOST() {
        AlertFixtures.agv(store, "AGV-B02", "D_S2", "T-AGV-B02", List.of(), 80, true); // 통신 끊김
        pickup("AGV-B02", 20);
        idleAgv(store, "AGV-B01", "D_S1"); // 대체: 94초
        busyAgv(store, "AGV-B03", "D_S1");
        busyAgv(store, "AGV-B04", "D_S1");
        bf(store, LineCondition.RUN, 1);

        MarginResult r = calculate();

        assertThat(r.calc().etaAgv()).isEqualTo(94);
        assertPrimary(r, LineStopCause.AGV_COMM_LOST, AlertNote.BODY_AGV_SHORTAGE);
    }

    @Test
    void 담당_AGV가_통신_끊김이고_대체도_없으면_판단_불가여도_AGV_COMM_LOST() {
        AlertFixtures.agv(store, "AGV-B02", "D_S2", "T-AGV-B02", List.of(), 80, true);
        pickup("AGV-B02", 20);
        busyAgv(store, "AGV-B01", "D_S1");
        busyAgv(store, "AGV-B03", "D_S1");
        busyAgv(store, "AGV-B04", "D_S1");
        bf(store, LineCondition.RUN, 1);

        MarginResult r = calculate();

        assertThat(r.calc().state()).isEqualTo(MarginState.UNKNOWN);
        assertPrimary(r, LineStopCause.AGV_COMM_LOST, AlertNote.BODY_AGV_SHORTAGE);
    }

    @Test
    void 무한대이고_작업_여부를_모르는_AGV가_있으면_UNKNOWN() {
        busyAgv(store, "AGV-B01", "D_S1");
        agvState(store, "AGV-B02", "D_WB", "", false, List.of(), null, null); // 남은 노드 수 모름
        busyAgv(store, "AGV-B03", "D_S1");
        busyAgv(store, "AGV-B04", "D_S1");
        bf(store, LineCondition.RUN, 1);

        MarginResult r = calculate();

        assertThat(r.calc().state()).isEqualTo(MarginState.UNKNOWN);
        assertPrimary(r, LineStopCause.UNKNOWN, AlertNote.BODY_AGV_SHORTAGE);
    }

    // ---- 멈춘·끊긴 AGV가 원인인지: 계산에 쓴 AGV보다 BF에 더 가까웠는가 (11/21 조정 1) ----

    @Test
    void 올_AGV가_없고_통신_끊김으로_뺀_AGV가_위치를_알면_AGV_COMM_LOST() {
        busyAgv(store, "AGV-B01", "D_S1");
        AlertFixtures.agv(store, "AGV-B02", "D_WB", "", List.of(), 80, true); // 18초 자리에서 끊김
        busyAgv(store, "AGV-B03", "D_S1");
        busyAgv(store, "AGV-B04", "D_S1");
        bf(store, LineCondition.RUN, 1);

        MarginResult r = calculate();

        assertThat(r.calc().state()).isEqualTo(MarginState.UNKNOWN); // 판단 불가여도 원인은 끊김
        assertPrimary(r, LineStopCause.AGV_COMM_LOST, AlertNote.BODY_AGV_SHORTAGE);
    }

    @Test
    void 진행_없음_AGV가_계산에_쓴_AGV보다_가까우면_유한이어도_AGV_STALLED() {
        idleAgv(store, "AGV-B04", "D_Q1"); // 28초 자리에서 멈춤
        stalled("AGV-B04");
        idleAgv(store, "AGV-B01", "D_S1"); // 계산에 쓴 AGV: 94초
        busyAgv(store, "AGV-B02", "D_S1");
        busyAgv(store, "AGV-B03", "D_S1");
        bf(store, LineCondition.RUN, 1);

        MarginResult r = calculate();

        assertThat(r.calc().etaAgv()).isEqualTo(94);
        assertPrimary(r, LineStopCause.AGV_STALLED, AlertNote.BODY_AGV_SHORTAGE);
    }

    @Test
    void 통신_끊김_AGV가_계산에_쓴_AGV보다_가까우면_유한이어도_AGV_COMM_LOST() {
        AlertFixtures.agv(store, "AGV-B02", "D_WB", "", List.of(), 80, true); // 18초 자리에서 끊김
        idleAgv(store, "AGV-B01", "D_S1"); // 94초
        busyAgv(store, "AGV-B03", "D_S1");
        busyAgv(store, "AGV-B04", "D_S1");
        bf(store, LineCondition.RUN, 1);

        assertPrimary(calculate(), LineStopCause.AGV_COMM_LOST, AlertNote.BODY_AGV_SHORTAGE);
    }

    @Test
    void 멀리_있는_멈춘_AGV가_있지만_원인이_아니면_AGV_SHORTAGE() {
        idleAgv(store, "AGV-B04", "D_S1"); // 94초 자리에서 멈춤
        stalled("AGV-B04");
        idleAgv(store, "AGV-B01", "D_S2"); // 계산에 쓴 AGV: 78초 (멈춘 AGV보다 가깝다)
        busyAgv(store, "AGV-B02", "D_S1");
        busyAgv(store, "AGV-B03", "D_S1");
        bf(store, LineCondition.RUN, 1);

        MarginResult r = calculate();

        assertThat(r.calc().etaAgv()).isEqualTo(78);
        assertPrimary(r, LineStopCause.AGV_SHORTAGE, AlertNote.BODY_AGV_SHORTAGE);
        assertThat(r.causes().getFirst().message()).contains("진행 없음 1대"); // 원인 줄에는 그대로 보인다
    }

    @Test
    void 멀리_있는_끊긴_AGV가_있지만_원인이_아니면_AGV_SHORTAGE() {
        AlertFixtures.agv(store, "AGV-B02", "D_S1", "", List.of(), 80, true); // 94초 자리에서 끊김
        idleAgv(store, "AGV-B01", "D_S2"); // 78초
        busyAgv(store, "AGV-B03", "D_S1");
        busyAgv(store, "AGV-B04", "D_S1");
        bf(store, LineCondition.RUN, 1);

        assertPrimary(calculate(), LineStopCause.AGV_SHORTAGE, AlertNote.BODY_AGV_SHORTAGE);
    }

    @Test
    void 멈춘_AGV의_위치를_모르면_더_가깝다고_보지_않는다() {
        busyAgv(store, "AGV-B01", "D_S1");
        busyAgv(store, "AGV-B02", "D_S1");
        busyAgv(store, "AGV-B03", "D_S1");
        idleAgv(store, "AGV-B04", "N_AISLE_7"); // 스테이션이 아닌 통로 노드
        stalled("AGV-B04");
        bf(store, LineCondition.RUN, 1);

        MarginResult r = calculate();

        assertThat(r.calc().state()).isEqualTo(MarginState.CANNOT_CLEAR);
        assertPrimary(r, LineStopCause.AGV_SHORTAGE, AlertNote.BODY_AGV_SHORTAGE);
    }

    // ---- 결정 원인 없음, 같은 입력 ----

    @Test
    void T_clear가_0이면_결정_원인이_없다() {
        busyAgv(store, "AGV-B01", "D_BF");
        pickup("AGV-B01", 0); // 담당 AGV가 바로 BF를 비운다
        bf(store, LineCondition.RUN, 2);

        MarginResult r = calculate();

        assertThat(r.calc().tClear()).isZero();
        assertThat(r.calc().primaryCause()).isNull();
        assertThat(r.causes()).isEmpty();
    }

    @Test
    void 같은_입력을_두_번_계산하면_결정_원인과_원인_줄이_같다() {
        AlertFixtures.agv(store, "AGV-B02", "D_S2", "T-AGV-B02", List.of(), 80, true);
        pickup("AGV-B02", 20);
        idleAgv(store, "AGV-B01", "D_S1");
        frontCargo();
        carWorking(store, "PV5-261116-0007", "CARGO", "S2", NOW, 100);

        MarginResult first = calculate();
        MarginResult second = calculate();

        assertThat(second.calc()).isEqualTo(first.calc());
        assertThat(second.causes()).isEqualTo(first.causes());
    }
}
