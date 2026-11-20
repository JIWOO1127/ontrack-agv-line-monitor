package com.sfaas3.team3.tracking.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import com.sfaas3.team3.tracking.domain.AgvStatus;
import com.sfaas3.team3.tracking.domain.EquipmentEvent;
import com.sfaas3.team3.tracking.domain.EquipmentState;
import com.sfaas3.team3.tracking.domain.KitEvent;
import com.sfaas3.team3.tracking.domain.KitStock;
import com.sfaas3.team3.tracking.domain.LineState;
import com.sfaas3.team3.tracking.domain.Vehicle;
import com.sfaas3.team3.tracking.domain.WorkOrderEvent;
import com.sfaas3.team3.tracking.dto.RejectReason;
import com.sfaas3.team3.tracking.repository.TrackingRepository;
import com.sfaas3.team3.tracking.repository.TrackingSnapshot;
import com.sfaas3.team3.tracking.service.HandleResult.Status;
import com.sfaas3.team3.tracking.support.Messages;
import com.sfaas3.team3.tracking.support.Messages.Msg;
import com.sfaas3.team3.tracking.support.MutableClock;
import com.sfaas3.team3.tracking.support.TestMasterData;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * 셀 키트 재고 (T3-64). 현재 수량 = 시뮬레이터가 보낸 처리 직후 잔량 stock 그대로(서버 계산 없음).
 * 키 = (zone_id, kit_code). 설비 → 구역은 기준정보 설비 시트, 조합은 재고 기준 시트(6행).
 * 메모리만(트랜잭션 없음 → 저장 직후 반영), 알림은 리스너로 받아 적는다.
 */
class KitStockTrackingTest {

    private static final Instant T0 = Instant.parse("2026-11-18T01:00:00Z");
    private static final TrackingChange S2_KIT = TrackingChange.kitStock("S2", "KIT-S2");
    private static final TrackingChange S4_KIT_S1 = TrackingChange.kitStock("S4", "KIT-S1");

    private final MutableClock clock = new MutableClock(T0);
    private final Messages msg = new Messages(clock);
    private final List<TrackingChange> changes = new ArrayList<>();
    private final TrackingService service = new TrackingService(TestMasterData.basic(), clock,
            TrackingRepository.NONE, List.of(changes::add));

    // ---- 초기값 ----

    @Test
    void 이벤트를_받기_전에는_재고_기준_6조합이_init_stock과_초기_적재_시각으로_나온다() {
        assertThat(service.kitStocks())
                .extracting(KitStock::zoneId, KitStock::kitCode, KitStock::qty, KitStock::maxQty,
                        KitStock::reorderPoint, KitStock::updatedAt)
                .containsExactly(
                        tuple("S1", "KIT-S1", 6, 8, 3, T0),
                        tuple("S2", "KIT-S2", 6, 8, 3, T0),
                        tuple("S3", "KIT-S3", 3, 4, 1, T0),
                        tuple("S4", "KIT-S1", 4, 6, 2, T0),
                        tuple("S4", "KIT-S2", 4, 6, 2, T0),
                        tuple("S4", "KIT-S3", 4, 6, 2, T0));
    }

    @Test
    void 초기_적재_시각보다_ts가_이른_이벤트도_현재값을_바꾼다() {
        clock.advance(Duration.ofSeconds(30));
        Msg early = kitConsumed("S2-EQ1", "KIT-S2", 5).with("ts", Messages.kst(T0, Duration.ofSeconds(-60)));

        accept(early);

        assertThat(qty("S2", "KIT-S2")).isEqualTo(5);
        assertThat(service.kitStock("S2", "KIT-S2").orElseThrow().updatedAt()).isEqualTo(T0.minusSeconds(60));
    }

    // ---- 덮어쓰기 ----

    @Test
    void 키트_사용은_stock으로_현재_수량을_덮어쓰고_updated_at은_이벤트_ts() {
        accept(kitConsumed("S2-EQ1", "KIT-S2", 5));
        clock.advance(Duration.ofSeconds(1));
        accept(kitConsumed("S2-EQ1", "KIT-S2", 2)); // 5 - 1 = 4가 아니라 보낸 값 2

        KitStock stock = service.kitStock("S2", "KIT-S2").orElseThrow();
        assertThat(stock.qty()).isEqualTo(2);
        assertThat(stock.updatedAt()).isEqualTo(T0.plusSeconds(1));
        assertThat(kitChanges()).containsExactly(S2_KIT, S2_KIT);
    }

    @Test
    void 키트_보충은_qty를_더하지_않고_stock으로_덮어쓴다() {
        accept(kitConsumed("S2-EQ1", "KIT-S2", 5));
        clock.advance(Duration.ofSeconds(1));
        accept(kitSupplied("S2-EQ1", "KIT-S2", 3, 10)); // 5 + 3 = 8이 아니라 보낸 값 10

        assertThat(qty("S2", "KIT-S2")).isEqualTo(10);
    }

    @Test
    void 음수_stock은_받아서_그대로_현재_수량이_된다() {
        accept(kitConsumed("S2-EQ1", "KIT-S2", -2));
        clock.advance(Duration.ofSeconds(1));
        accept(kitSupplied("S2-EQ1", "KIT-S2", 1, -1));

        assertThat(qty("S2", "KIT-S2")).isEqualTo(-1);
    }

    @Test
    void 같은_셀의_여러_설비_이벤트는_한_항목으로_합친다() {
        accept(kitConsumed("S4-EQ1", "KIT-S1", 3));
        clock.advance(Duration.ofSeconds(1));
        accept(kitConsumed("S4-EQ2", "KIT-S1", 2));

        assertThat(service.kitStocks()).filteredOn(k -> k.zoneId().equals("S4") && k.kitCode().equals("KIT-S1"))
                .singleElement().extracting(KitStock::qty).isEqualTo(2);
        assertThat(service.kitStocks()).hasSize(6);
        assertThat(kitChanges()).containsExactly(S4_KIT_S1, S4_KIT_S1);
    }

    @Test
    void S4는_키트마다_따로_센다() {
        accept(kitConsumed("S4-EQ1", "KIT-S2", 3));

        assertThat(qty("S4", "KIT-S2")).isEqualTo(3);
        assertThat(qty("S4", "KIT-S1")).isEqualTo(4); // init_stock 그대로
    }

    // ---- 중복·순서 ----

    @Test
    void 같은_msg_id가_다시_오면_현재값과_알림에_한_번만_반영한다() {
        Msg event = kitConsumed("S2-EQ1", "KIT-S2", 5);

        accept(event);
        assertThat(send(event)).isEqualTo(Status.DUPLICATE);

        assertThat(qty("S2", "KIT-S2")).isEqualTo(5);
        assertThat(kitChanges()).containsExactly(S2_KIT);
    }

    @Test
    void 더_오래된_ts는_이력에는_남지만_현재값과_발행을_바꾸지_않는다() {
        Msg older = kitConsumed("S2-EQ1", "KIT-S2", 7);
        clock.advance(Duration.ofSeconds(5));
        accept(kitConsumed("S2-EQ1", "KIT-S2", 4));
        changes.clear();

        accept(older); // 5초 앞선 ts가 늦게 도착

        assertThat(qty("S2", "KIT-S2")).isEqualTo(4);
        assertThat(service.kitStock("S2", "KIT-S2").orElseThrow().updatedAt()).isEqualTo(T0.plusSeconds(5));
        assertThat(kitChanges()).isEmpty();
        assertThat(service.equipEvents("S2-EQ1")).extracting(e -> e.stock()).containsExactly(7, 4); // 이력은 남는다
    }

    @Test
    void 같은_ts면_먼저_저장된_이벤트를_유지하고_나중_것은_발행하지_않는다() {
        accept(kitConsumed("S4-EQ1", "KIT-S1", 3));
        changes.clear();

        accept(kitConsumed("S4-EQ2", "KIT-S1", 9)); // 같은 ts, 다른 설비

        assertThat(qty("S4", "KIT-S1")).isEqualTo(3);
        assertThat(kitChanges()).isEmpty();
    }

    // ---- 거절 ----

    @Test
    void stock이_없으면_MISSING_FIELD이고_현재값은_그대로() {
        assertRejected(kitConsumed("S2-EQ1", "KIT-S2", 1).without("stock"), RejectReason.MISSING_FIELD);
        assertRejected(kitSupplied("S2-EQ1", "KIT-S2", 3, 1).without("stock"), RejectReason.MISSING_FIELD);

        assertThat(qty("S2", "KIT-S2")).isEqualTo(6);
        assertThat(kitChanges()).isEmpty();
    }

    @Test
    void 기준정보에_없는_설비나_키트는_UNKNOWN_ID() {
        assertRejected(kitConsumed("S9-EQ9", "KIT-S2", 1), RejectReason.UNKNOWN_ID);
        assertRejected(kitConsumed("S2-EQ1", "KIT-S9", 1), RejectReason.UNKNOWN_ID);
        assertRejected(kitSupplied("S2-EQ1", "KIT-S9", 3, 1), RejectReason.UNKNOWN_ID);
    }

    @Test
    void 재고_기준에_없는_셀_키트_조합은_UNKNOWN_ID이고_이력에도_남지_않는다() {
        assertRejected(kitConsumed("S1-EQ1", "KIT-S2", 1), RejectReason.UNKNOWN_ID); // S1에는 KIT-S1만
        assertRejected(kitSupplied("M1-EQ1", "KIT-S1", 1, 1), RejectReason.UNKNOWN_ID); // 셀이 아닌 구역

        assertThat(service.equipEvents("S1-EQ1")).isEmpty();
        assertThat(service.kitStocks()).extracting(KitStock::qty).containsExactly(6, 6, 3, 4, 4, 4);
        assertThat(changes).isEmpty();
    }

    @Test
    void 키트가_아닌_설비_이벤트는_재고에_영향이_없다() {
        accept(msg.equipEvent("S2-EQ1", "fault"));

        assertThat(kitChanges()).isEmpty();
        assertThat(qty("S2", "KIT-S2")).isEqualTo(6);
    }

    // ---- 복원 ----

    @Test
    void 복원하면_셀_키트별_최신_이벤트로_채우고_알림은_보내지_않는다() {
        List<KitEvent> saved = List.of(
                new KitEvent(1, "m-1", "S2-EQ1", "KIT-S2", -3, T0.minusSeconds(30)),
                new KitEvent(2, "m-2", "S4-EQ1", "KIT-S1", 5, T0.minusSeconds(20)),
                new KitEvent(3, "m-3", "S4-EQ2", "KIT-S1", 1, T0.minusSeconds(10)), // 같은 S4, 더 늦은 ts
                new KitEvent(4, "m-4", "S4-EQ1", "KIT-S3", 7, T0.minusSeconds(5)),
                new KitEvent(5, "m-5", "S4-EQ2", "KIT-S3", 8, T0.minusSeconds(5)), // 같은 ts → 먼저 저장된 4
                new KitEvent(6, "m-6", "S1-EQ1", "KIT-S2", 9, T0)); // 지금 기준에 없는 조합은 버린다
        List<TrackingChange> restoredChanges = new ArrayList<>();
        TrackingService restored = new TrackingService(TestMasterData.basic(), clock, repositoryWith(saved),
                List.of(restoredChanges::add));

        restored.restore();

        assertThat(restored.kitStocks())
                .extracting(KitStock::zoneId, KitStock::kitCode, KitStock::qty, KitStock::updatedAt)
                .containsExactly(
                        tuple("S1", "KIT-S1", 6, T0),
                        tuple("S2", "KIT-S2", -3, T0.minusSeconds(30)),
                        tuple("S3", "KIT-S3", 3, T0),
                        tuple("S4", "KIT-S1", 1, T0.minusSeconds(10)),
                        tuple("S4", "KIT-S2", 4, T0),
                        tuple("S4", "KIT-S3", 7, T0.minusSeconds(5)));
        assertThat(restoredChanges).isEmpty();
    }

    @Test
    void 복원한_값보다_오래된_이벤트는_재시작_뒤에도_현재값을_바꾸지_않는다() {
        TrackingService restored = new TrackingService(TestMasterData.basic(), clock,
                repositoryWith(List.of(new KitEvent(10, "m-10", "S2-EQ1", "KIT-S2", 2, T0))), List.of(changes::add));
        restored.restore();

        Msg older = kitConsumed("S2-EQ1", "KIT-S2", 5).with("ts", Messages.kst(T0, Duration.ofSeconds(-1)));
        assertThat(restored.handle(older.topic(), older.json()).status()).isEqualTo(Status.ACCEPTED);

        assertThat(restored.kitStock("S2", "KIT-S2").orElseThrow().qty()).isEqualTo(2);
        assertThat(kitChanges()).isEmpty();
    }

    // ---- 경보용: 이벤트를 받은 값만 (T3-93) ----

    @Test
    void 경보용_재고는_이벤트를_받기_전에는_없다() {
        // init_stock은 받은 값이 아니다(값이 0이어도). 정지 권고가 이것으로 결품을 판단하면 안 된다
        assertThat(service.reportedKitStock("S4", "KIT-S1")).isEmpty();
        assertThat(service.reportedKitStock("S2", "KIT-S2")).isEmpty();
    }

    @Test
    void 경보용_재고는_이벤트를_받으면_그_stock이다() {
        accept(kitConsumed("S2-EQ1", "KIT-S2", 0));

        assertThat(service.reportedKitStock("S2", "KIT-S2")).hasValueSatisfying(s -> {
            assertThat(s.qty()).isZero();
            assertThat(s.inboundQty()).isZero(); // 공급 중 task 없음
        });
        assertThat(service.reportedKitStock("S4", "KIT-S2")).isEmpty(); // 다른 셀은 여전히 못 받음
    }

    @Test
    void 경보용_재고는_복원한_이벤트도_받은_값으로_친다() {
        TrackingService restored = new TrackingService(TestMasterData.basic(), clock,
                repositoryWith(List.of(new KitEvent(10, "m-10", "S2-EQ1", "KIT-S2", -1, T0))), List.of());
        restored.restore();

        assertThat(restored.reportedKitStock("S2", "KIT-S2").orElseThrow().qty()).isEqualTo(-1);
        assertThat(restored.reportedKitStock("S1", "KIT-S1")).isEmpty();
    }

    // ---- 도움 ----

    private Msg kitConsumed(String equipId, String kitCode, int stock) {
        return msg.equipEvent(equipId, "kit-consumed").with("kit_code", kitCode).with("stock", stock);
    }

    private Msg kitSupplied(String equipId, String kitCode, int qty, int stock) {
        return msg.equipEvent(equipId, "kit-supplied").with("kit_code", kitCode).with("qty", qty)
                .with("stock", stock);
    }

    private int qty(String zoneId, String kitCode) {
        return service.kitStock(zoneId, kitCode).orElseThrow().qty();
    }

    private List<TrackingChange> kitChanges() {
        return changes.stream().filter(c -> c.kind() == TrackingChange.Kind.KIT_STOCK).toList();
    }

    private Status send(Msg m) {
        return service.handle(m.topic(), m.json()).status();
    }

    private void accept(Msg m) {
        assertThat(send(m)).as(m.json()).isEqualTo(Status.ACCEPTED);
    }

    private void assertRejected(Msg m, RejectReason reason) {
        HandleResult result = service.handle(m.topic(), m.json());
        assertThat(result.status()).as(m.json()).isEqualTo(Status.REJECTED);
        assertThat(result.reason()).as(m.json()).isEqualTo(reason);
    }

    /** 저장된 키트 이벤트만 돌려주는 저장소 (나머지는 비어 있음) */
    private static TrackingRepository repositoryWith(List<KitEvent> kitEvents) {
        return new TrackingRepository() {
            @Override
            public void saveVehicle(Vehicle vehicle, WorkOrderEvent event) {
            }

            @Override
            public void saveEquipment(EquipmentState state, EquipmentEvent event) {
            }

            @Override
            public void saveLine(LineState state) {
            }

            @Override
            public void saveAgv(AgvStatus status) {
            }

            @Override
            public TrackingSnapshot loadAll() {
                return TrackingSnapshot.empty();
            }

            @Override
            public List<KitEvent> loadLatestKitEvents() {
                return kitEvents;
            }
        };
    }
}
