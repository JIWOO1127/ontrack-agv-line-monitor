package com.sfaas3.team3.alert.service;

import static com.sfaas3.team3.alert.support.AlertFixtures.T0;
import static com.sfaas3.team3.alert.support.AlertFixtures.bf;
import static com.sfaas3.team3.alert.support.AlertFixtures.carArrived;
import static com.sfaas3.team3.alert.support.AlertFixtures.carInBf;
import static com.sfaas3.team3.alert.support.AlertFixtures.carWorking;
import static com.sfaas3.team3.alert.support.AlertFixtures.equipment;
import static com.sfaas3.team3.alert.support.AlertFixtures.idleAgv;
import static org.assertj.core.api.Assertions.assertThat;

import com.sfaas3.team3.alert.domain.Alert;
import com.sfaas3.team3.alert.domain.AlertMasterData;
import com.sfaas3.team3.alert.domain.AlertNote;
import com.sfaas3.team3.alert.domain.AlertType;
import com.sfaas3.team3.alert.support.AlertFixtures;
import com.sfaas3.team3.alert.support.InMemoryAlertRepository;
import com.sfaas3.team3.tracking.domain.EquipState;
import com.sfaas3.team3.tracking.domain.KitStock;
import com.sfaas3.team3.tracking.domain.LineCondition;
import com.sfaas3.team3.tracking.repository.InMemoryCurrentStateStore;
import com.sfaas3.team3.tracking.support.MutableClock;
import java.time.Duration;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * 기준정보 다시 불러오기(reload, T3-24) 때 키트 기준정보(specKits·kitStationZones)도 새로 쓴다 (T3-93).
 *
 * 장면: S2 키트 재고 0(이벤트를 받은 값), S2에 도착했지만 시작하지 않은 CARGO 차, S4 고장, 공급 작업 없음.
 * 키트 기준정보가 없으면 결품을 판단할 수 없어 지금처럼 셀 사이클(CELL_FULL)로, 있으면 결품(KIT_SHORTAGE)으로 본다.
 */
class AlertServiceKitReloadTest {

    private final MutableClock clock = new MutableClock(T0.plusSeconds(600));
    private final InMemoryCurrentStateStore store = new InMemoryCurrentStateStore();
    private final InMemoryAlertRepository repository = new InMemoryAlertRepository();
    /** S2 KIT-S2만 이벤트를 받았고 재고 0 */
    private final KitStockSource kitStocks = (zone, kit) -> "S2".equals(zone) && "KIT-S2".equals(kit)
            ? Optional.of(new KitStock("S2", "KIT-S2", 0, 8, 3, 0, T0)) : Optional.empty();
    private AlertService service;

    @BeforeEach
    void setUp() {
        service = AlertService.create(repository, (channel, message) -> { }, store, AlertFixtures.settings(),
                withoutKits(AlertFixtures.master()), clock, kitStocks);
        carWorking(store, "PV5-261116-0010", "CARGO", "M5", clock.instant(), 72); // t_next 52초
        idleAgv(store, "AGV-B01", "D_WB");                                        // BF까지 18초
        bf(store, LineCondition.RUN, 1);                                          // T_full 176초
        carInBf(store, "PV5-261116-0009", "CARGO", clock.instant(), 30);
        carArrived(store, "PV5-261116-0008", "CARGO", "S2", clock.instant(), 30);
        equipment(store, "S4-EQ1", EquipState.FAULT);
    }

    @Test
    void 키트_기준정보가_없으면_결품을_판단하지_않고_셀_사이클로_CELL_FULL() {
        service.evaluate();

        Alert risk = lineStopRisk();
        assertThat(risk.calc().etaCell()).isEqualTo(220); // S2 사이클 전체
        assertThat(risk.causes()).extracting(AlertNote::code)
                .contains(AlertNote.CELL_FULL)
                .doesNotContain(AlertNote.KIT_SHORTAGE);
    }

    @Test
    void 키트_기준정보가_있는_기준정보로_reload하면_다음_판정부터_KIT_SHORTAGE() {
        service.evaluate(); // reload 전: CELL_FULL로 열림

        service.reload(AlertFixtures.settings(), AlertFixtures.master()); // 키트 시트·키트 하역 스테이션 있음
        clock.advance(Duration.ofSeconds(1));
        service.evaluate();

        Alert risk = lineStopRisk();
        assertThat(risk.calc().etaCell()).isInfinite(); // 공급 작업이 없어 S2를 못 쓴다(확정)
        assertThat(risk.causes()).extracting(AlertNote::code)
                .contains(AlertNote.KIT_SHORTAGE)
                .doesNotContain(AlertNote.CELL_FULL);
        assertThat(risk.causes()).contains(
                new AlertNote(AlertNote.KIT_SHORTAGE, "결품: S2 키트 0개, 공급 중 0개 · 공급 작업 없음"));
    }

    /** 키트 시트·키트 하역 스테이션만 뺀 같은 기준정보 (키트 기준정보 추가 전 호환 생성자) */
    private static AlertMasterData withoutKits(AlertMasterData m) {
        return new AlertMasterData(m.mainZones(), m.bfZone(), m.bfStation(), m.specCells(), m.cellCycles(),
                m.cellEquipments(), m.nodeStations(), m.timeToBfEmpty(), m.bodyAgvIds(), m.inverterEquipIds(),
                m.equipIds(), m.nonMonitoredEquipIds());
    }

    private Alert lineStopRisk() {
        return repository.findActive().stream()
                .filter(a -> a.type() == AlertType.LINE_STOP_RISK)
                .findFirst()
                .orElseThrow();
    }
}
