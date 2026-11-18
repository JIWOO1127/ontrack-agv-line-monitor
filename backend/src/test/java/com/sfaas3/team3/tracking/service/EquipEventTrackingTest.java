package com.sfaas3.team3.tracking.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import com.sfaas3.team3.tracking.domain.AgvStatus;
import com.sfaas3.team3.tracking.domain.EquipEventEntry;
import com.sfaas3.team3.tracking.domain.EquipState;
import com.sfaas3.team3.tracking.domain.EquipmentEvent;
import com.sfaas3.team3.tracking.domain.EquipmentState;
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

/** 설비 이벤트 `equip/{id}/event` (계약 3.3, T3-47). 메모리만, 알림은 리스너로 받아 적는다. */
class EquipEventTrackingTest {

    private static final String EQUIP = "S2-EQ1";
    private static final Instant T0 = Instant.parse("2026-11-16T01:00:00Z");
    private static final TrackingChange EQUIP_CHANGE = new TrackingChange(TrackingChange.Kind.EQUIPMENT, EQUIP);

    private final MutableClock clock = new MutableClock(T0);
    private final Messages msg = new Messages(clock);
    private final List<TrackingChange> changes = new ArrayList<>();
    private final TrackingService service = new TrackingService(TestMasterData.basic(), clock,
            TrackingRepository.NONE, List.of(changes::add));

    // ---- 정상 ----

    @Test
    void 이벤트_5종을_받으면_필드_그대로_기록하고_받을_때마다_EQUIPMENT_알림을_보낸다() {
        accept(msg.equipEvent(EQUIP, "judgment"));
        accept(msg.equipEvent(EQUIP, "fault"));
        accept(msg.equipEvent(EQUIP, "recover"));
        accept(msg.equipEvent(EQUIP, "kit-consumed"));
        accept(msg.equipEvent(EQUIP, "kit-supplied"));

        assertThat(service.equipEvents(EQUIP))
                .extracting(EquipEventEntry::eventType, EquipEventEntry::bodyNo, EquipEventEntry::result,
                        EquipEventEntry::ngCode, EquipEventEntry::alarmCode, EquipEventEntry::kitCode,
                        EquipEventEntry::qty, EquipEventEntry::stock)
                .containsExactly(
                        tuple("JUDGMENT", "PV5-261116-0003", "NG", "NG03", null, null, null, null),
                        tuple("FAULT", null, null, null, "EQ_FAULT", null, null, null),
                        tuple("RECOVER", null, null, null, null, null, null, null),
                        tuple("KIT_CONSUMED", "PV5-261116-0003", null, null, null, "KIT-S2", null, 5),
                        tuple("KIT_SUPPLIED", null, null, null, null, "KIT-S2", 3, 8));
        assertThat(service.equipEvents(EQUIP)).allSatisfy(e -> {
            assertThat(e.equipId()).isEqualTo(EQUIP);
            assertThat(e.ts()).isEqualTo(T0);
        });
        // 키트 이벤트는 셀 키트 재고도 바꾸므로 KIT_STOCK 알림이 뒤따른다 (T3-64).
        // 다섯 개가 같은 ts라 보충은 먼저 저장된 사용 이벤트를 넘지 못해 재고 알림이 없다(같은 ts는 선저장 우선)
        TrackingChange kit = TrackingChange.kitStock("S2", "KIT-S2");
        assertThat(changes).containsExactly(EQUIP_CHANGE, EQUIP_CHANGE, EQUIP_CHANGE, EQUIP_CHANGE, kit,
                EQUIP_CHANGE);
    }

    @Test
    void 판정_OK는_ng_code가_null이면_받는다() {
        accept(msg.equipEvent(EQUIP, "judgment").with("result", "OK").with("ng_code", null));

        assertThat(service.equipEvents(EQUIP)).extracting(EquipEventEntry::result, EquipEventEntry::ngCode)
                .containsExactly(tuple("OK", null));
    }

    @Test
    void 이벤트는_설비_상태를_바꾸지_않는다() {
        accept(msg.equipStatus(EQUIP, "RUN"));
        List<EquipmentEvent> historyBefore = service.equipmentHistory(EQUIP);

        accept(msg.equipEvent(EQUIP, "fault"));

        EquipmentState state = service.equipment(EQUIP).orElseThrow();
        assertThat(state.state()).isEqualTo(EquipState.RUN); // 상태는 status 메시지로만 바뀐다
        assertThat(state.alarmCode()).isNull();
        assertThat(service.equipmentHistory(EQUIP)).isEqualTo(historyBefore);
    }

    @Test
    void 상태_메시지를_받은_적_없는_설비도_이벤트는_기록한다() {
        accept(msg.equipEvent(EQUIP, "kit-consumed"));

        assertThat(service.equipment(EQUIP)).isEmpty();
        assertThat(service.equipEvents(EQUIP)).hasSize(1);
    }

    @Test
    void 받은_적_없는_설비는_빈_목록() {
        assertThat(service.equipEvents("CHA-EQ1")).isEmpty();
    }

    @Test
    void RECOVER에_alarm_code가_오면_받되_null로_기록한다() {
        accept(msg.equipEvent(EQUIP, "recover").with("alarm_code", "EQ_FAULT"));

        assertThat(service.equipEvents(EQUIP)).extracting(EquipEventEntry::alarmCode).containsExactly((String) null);
    }

    // ---- 순서·개수 ----

    @Test
    void 최근_이벤트는_20개까지이고_넘으면_오래된_것부터_빠진다() {
        for (int stock = 21; stock >= 1; stock--) { // 21개: stock 21이 가장 오래됨
            accept(msg.equipEvent(EQUIP, "kit-consumed").with("stock", stock));
            clock.advance(Duration.ofSeconds(1));
        }

        List<EquipEventEntry> events = service.equipEvents(EQUIP);
        assertThat(events).hasSize(20);
        assertThat(events.getFirst().stock()).isEqualTo(20);
        assertThat(events.getLast().stock()).isEqualTo(1);
    }

    @Test
    void 늦게_도착한_이벤트도_ts_순서로_놓는다() {
        Msg earlier = msg.equipEvent(EQUIP, "kit-consumed").with("stock", 6);
        clock.advance(Duration.ofSeconds(1));
        accept(msg.equipEvent(EQUIP, "kit-consumed").with("stock", 5));
        accept(earlier); // 1초 앞선 ts가 나중에 도착

        assertThat(service.equipEvents(EQUIP)).extracting(EquipEventEntry::stock).containsExactly(6, 5);
    }

    // ---- 같은 메시지 두 번 ----

    @Test
    void 같은_msg_id가_두_번_오면_두_번째는_DUPLICATE이고_기록과_알림이_한_번() {
        Msg event = msg.equipEvent(EQUIP, "fault");

        assertThat(send(event)).isEqualTo(Status.ACCEPTED);
        assertThat(send(event)).isEqualTo(Status.DUPLICATE);

        assertThat(service.equipEvents(EQUIP)).hasSize(1);
        assertThat(changes).containsExactly(EQUIP_CHANGE);
    }

    // ---- 거부: 공통 ----

    @Test
    void 기준정보에_없는_설비는_UNKNOWN_ID() {
        assertRejected(msg.equipEvent("S9-EQ9", "fault"), RejectReason.UNKNOWN_ID);
    }

    @Test
    void 공통_필수_필드가_없으면_MISSING_FIELD() {
        assertRejected(msg.equipEvent(EQUIP, "fault").without("msg_id"), RejectReason.MISSING_FIELD);
        assertRejected(msg.equipEvent(EQUIP, "fault").without("ts"), RejectReason.MISSING_FIELD);
        assertRejected(msg.equipEvent(EQUIP, "fault").without("equip_id"), RejectReason.MISSING_FIELD);
        assertRejected(msg.equipEvent(EQUIP, "fault").without("event_type"), RejectReason.MISSING_FIELD);
    }

    @Test
    void 모르는_event_type은_INVALID_VALUE() {
        assertRejected(msg.equipEvent(EQUIP, "fault").with("event_type", "WARNING"), RejectReason.INVALID_VALUE);
    }

    @Test
    void ts가_5초_넘게_미래면_FUTURE_TS() {
        Msg future = msg.equipEvent(EQUIP, "fault").with("ts", Messages.kst(T0, Duration.ofSeconds(6)));

        assertRejected(future, RejectReason.FUTURE_TS);
    }

    // ---- 거부: event_type별 ----

    @Test
    void 판정은_body_no와_result가_있어야_하고_result는_OK_NG() {
        assertRejected(msg.equipEvent(EQUIP, "judgment").without("body_no"), RejectReason.MISSING_FIELD);
        assertRejected(msg.equipEvent(EQUIP, "judgment").without("result"), RejectReason.MISSING_FIELD);
        assertRejected(msg.equipEvent(EQUIP, "judgment").with("result", "PASS"), RejectReason.INVALID_VALUE);
    }

    @Test
    void 판정_NG는_ng_code가_있어야_하고_NG01부터_NG07() {
        assertRejected(msg.equipEvent(EQUIP, "judgment").with("ng_code", null), RejectReason.MISSING_FIELD);
        assertRejected(msg.equipEvent(EQUIP, "judgment").with("ng_code", "NG08"), RejectReason.INVALID_VALUE);
        assertThat(send(msg.equipEvent(EQUIP, "judgment").with("ng_code", "NG07"))).isEqualTo(Status.ACCEPTED);
    }

    @Test
    void 판정_OK인데_ng_code가_있으면_INVALID_VALUE() {
        assertRejected(msg.equipEvent(EQUIP, "judgment").with("result", "OK"), RejectReason.INVALID_VALUE);
    }

    @Test
    void FAULT는_alarm_code가_있어야_한다() {
        assertRejected(msg.equipEvent(EQUIP, "fault").with("alarm_code", null), RejectReason.MISSING_FIELD);
    }

    @Test
    void 키트_사용은_body_no_kit_code_stock이_있어야_한다() {
        assertRejected(msg.equipEvent(EQUIP, "kit-consumed").without("body_no"), RejectReason.MISSING_FIELD);
        assertRejected(msg.equipEvent(EQUIP, "kit-consumed").without("kit_code"), RejectReason.MISSING_FIELD);
        assertRejected(msg.equipEvent(EQUIP, "kit-consumed").without("stock"), RejectReason.MISSING_FIELD);
        assertThat(send(msg.equipEvent(EQUIP, "kit-consumed").with("stock", 0))).isEqualTo(Status.ACCEPTED);
    }

    // 11/18 결정: 시험 정책이 "재고 0이어도 공정을 멈추지 않음"이라 시뮬레이터가 음수 stock을 보낸다. 막지 않고 그대로 받는다.
    // (전에는 stock >= 0만 받았다. 계약 변경에 맞춰 이 테스트의 기대를 바꿨다)
    @Test
    void 키트_사용의_음수_stock도_받아서_그대로_기록한다() {
        assertThat(send(msg.equipEvent(EQUIP, "kit-consumed").with("stock", -1))).isEqualTo(Status.ACCEPTED);
        assertThat(service.equipEvents(EQUIP)).last().extracting(EquipEventEntry::stock).isEqualTo(-1);
    }

    @Test
    void 키트_시트에_없는_kit_code는_UNKNOWN_ID() {
        assertRejected(msg.equipEvent(EQUIP, "kit-consumed").with("kit_code", "KIT-S9"), RejectReason.UNKNOWN_ID);
        assertRejected(msg.equipEvent(EQUIP, "kit-supplied").with("kit_code", "KIT-S9"), RejectReason.UNKNOWN_ID);
    }

    @Test
    void 키트_보충은_kit_code_qty_stock이_있어야_하고_qty는_1_이상() {
        assertRejected(msg.equipEvent(EQUIP, "kit-supplied").without("kit_code"), RejectReason.MISSING_FIELD);
        assertRejected(msg.equipEvent(EQUIP, "kit-supplied").without("qty"), RejectReason.MISSING_FIELD);
        assertRejected(msg.equipEvent(EQUIP, "kit-supplied").without("stock"), RejectReason.MISSING_FIELD);
        assertRejected(msg.equipEvent(EQUIP, "kit-supplied").with("qty", 0), RejectReason.INVALID_VALUE);
    }

    @Test
    void 키트_보충_뒤에도_음수_stock이면_그대로_받는다() { // 결품이 깊으면 보충해도 아직 음수일 수 있다
        assertThat(send(msg.equipEvent(EQUIP, "kit-supplied").with("stock", -2))).isEqualTo(Status.ACCEPTED);
        assertThat(service.equipEvents(EQUIP)).last().extracting(EquipEventEntry::stock).isEqualTo(-2);
    }

    // ---- 복구 ----

    @Test
    void 복구하면_설비별_최근_이벤트를_채우고_알림은_보내지_않는다() {
        EquipEventEntry saved = new EquipEventEntry("m-1", EQUIP, "KIT_CONSUMED", "PV5-261116-0003", null, null,
                null, "KIT-S2", null, 4, T0.minusSeconds(60), T0.minusSeconds(60));
        List<TrackingChange> restoredChanges = new ArrayList<>();
        TrackingService restored = new TrackingService(TestMasterData.basic(), clock,
                repositoryWith(List.of(saved)), List.of(restoredChanges::add));

        restored.restore();

        assertThat(restored.equipEvents(EQUIP)).containsExactly(saved);
        assertThat(restoredChanges).isEmpty();
        // 복구한 msg_id가 다시 오면 중복으로 막는다
        Msg again = msg.equipEvent(EQUIP, "kit-consumed").with("msg_id", "m-1");
        assertThat(restored.handle(again.topic(), again.json()).status()).isEqualTo(Status.DUPLICATE);
    }

    // ---- 도움 ----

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

    /** 저장된 설비 이벤트만 돌려주는 저장소 (나머지는 비어 있음) */
    private static TrackingRepository repositoryWith(List<EquipEventEntry> events) {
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
            public List<EquipEventEntry> loadRecentEquipEvents(int perEquip) {
                return events;
            }
        };
    }
}
