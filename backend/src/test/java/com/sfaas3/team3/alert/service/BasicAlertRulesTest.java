package com.sfaas3.team3.alert.service;

import static com.sfaas3.team3.alert.support.AlertFixtures.T0;
import static org.assertj.core.api.Assertions.assertThat;

import com.sfaas3.team3.alert.domain.Alert;
import com.sfaas3.team3.alert.domain.AlertLevel;
import com.sfaas3.team3.alert.domain.AlertNote;
import com.sfaas3.team3.alert.domain.AlertStatus;
import com.sfaas3.team3.alert.domain.AlertType;
import com.sfaas3.team3.alert.domain.TargetKind;
import com.sfaas3.team3.tracking.domain.AgvStatus;
import com.sfaas3.team3.tracking.domain.EquipState;
import com.sfaas3.team3.tracking.domain.EquipmentState;
import com.sfaas3.team3.tracking.domain.FmsTask;
import com.sfaas3.team3.tracking.domain.LineCondition;
import com.sfaas3.team3.tracking.domain.LineState;
import com.sfaas3.team3.tracking.dto.AgvStateMessage.Load;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** 기본 경보 (B07, B15). 바뀐 경보는 저장한 것처럼 id를 붙여 book에 넣는다 */
class BasicAlertRulesTest {

    private final AlertBook book = new AlertBook();
    private final BasicAlertRules rules = new BasicAlertRules(book, Set.of("Q-CV1"));
    private long nextId = 1;

    /** 저장한 것처럼 id를 붙여 book에 넣고, 저장된 값을 돌려준다 */
    private List<Alert> save(List<Alert> changed) {
        List<Alert> saved = changed.stream().map(a -> a.id() == null ? a.withId(nextId++) : a).toList();
        saved.forEach(book::put);
        return saved;
    }

    private List<Alert> equipment(String id, EquipState state, long second) {
        return save(rules.onEquipment(EquipmentState.first(id, state, null, state == EquipState.FAULT ? "CELL_FAULT"
                : null, T0, T0), T0.plusSeconds(second)));
    }

    @Test
    void 설비_FAULT면_EQUIP_FAULT_CRITICAL이_열리고_복구되면_해제() {
        Alert open = equipment("S2-EQ2", EquipState.FAULT, 0).getFirst();
        assertThat(open.type()).isEqualTo(AlertType.EQUIP_FAULT);
        assertThat(open.level()).isEqualTo(AlertLevel.CRITICAL);
        assertThat(open.target()).isEqualTo("S2-EQ2");
        assertThat(open.causes().getFirst().message()).contains("CELL_FAULT");

        Alert cleared = equipment("S2-EQ2", EquipState.IDLE, 12).getFirst();
        assertThat(cleared.status()).isEqualTo(AlertStatus.CLEARED);
        assertThat(cleared.id()).isEqualTo(open.id());
        assertThat(book.all()).isEmpty();
    }

    @Test
    void 같은_FAULT가_1초마다_다시_와도_경보는_하나이고_보낼_것이_없다() {
        equipment("S2-EQ2", EquipState.FAULT, 0);

        assertThat(equipment("S2-EQ2", EquipState.FAULT, 1)).isEmpty();
        assertThat(book.all()).hasSize(1);
    }

    @Test
    void 인버터_설비의_FAULT는_INV_TRIP() {
        assertThat(equipment("Q-CV1", EquipState.FAULT, 0).getFirst().type()).isEqualTo(AlertType.INV_TRIP);
    }

    @Test
    void 설비_통신_끊김은_COMM_LOST_WARNING_다시_받으면_해제() {
        Alert lost = equipment("Q1-EQ1", EquipState.COMM_LOST, 0).getFirst();
        assertThat(lost.type()).isEqualTo(AlertType.COMM_LOST);
        assertThat(lost.level()).isEqualTo(AlertLevel.WARNING);

        assertThat(equipment("Q1-EQ1", EquipState.IDLE, 2).getFirst().status()).isEqualTo(AlertStatus.CLEARED);
    }

    @Test
    void 자체_통신을_감시하지_않는_충전기는_COMM_LOST_경보를_열지_않고_기존_경보도_해제() {
        AlertBook chargerBook = new AlertBook();
        BasicAlertRules before = new BasicAlertRules(chargerBook, Set.of(), Set.of());
        Alert opened = before.onEquipment(EquipmentState.first("CHA-EQ1", EquipState.COMM_LOST, null, null,
                T0, T0), T0).getFirst().withId(1);
        chargerBook.put(opened);

        BasicAlertRules after = new BasicAlertRules(chargerBook, Set.of(), Set.of("CHA-EQ1"));

        assertThat(after.onEquipment(EquipmentState.first("CHA-EQ1", EquipState.COMM_LOST, null, null,
                T0, T0), T0.plusSeconds(1))).singleElement()
                .satisfies(alert -> assertThat(alert.status()).isEqualTo(AlertStatus.CLEARED));
        assertThat(chargerBook.all()).singleElement(); // 저장 전에는 바뀐 경보만 돌려준다
    }

    @Test
    void 고장_중에_통신이_끊겨도_고장_경보는_그대로() {
        equipment("S2-EQ2", EquipState.FAULT, 0);

        equipment("S2-EQ2", EquipState.COMM_LOST, 5);

        assertThat(book.active(new Alert.Key(AlertType.EQUIP_FAULT, TargetKind.EQUIPMENT, "S2-EQ2"))).isPresent();
        assertThat(book.all()).hasSize(2); // 고장 + 통신 끊김
    }

    @Test
    void 라인_BLOCKED면_LINE_BLOCKED_다른_상태가_오면_해제() {
        Alert blocked = save(rules.onLine(new LineState("M5", LineCondition.BLOCKED, 0, 0, "BF 만차", T0, T0), T0))
                .getFirst();
        assertThat(blocked.type()).isEqualTo(AlertType.LINE_BLOCKED);
        assertThat(blocked.targetKind()).isEqualTo(TargetKind.ZONE);
        assertThat(blocked.causes().getFirst().message()).contains("BF 만차");

        List<Alert> run = save(rules.onLine(new LineState("M5", LineCondition.RUN, 0, 0, null, T0, T0),
                T0.plusSeconds(30)));
        assertThat(run).extracting(Alert::status).containsExactly(AlertStatus.CLEARED);
    }

    @Test
    void AGV_통신_끊김은_COMM_LOST() {
        AgvStatus lost = new AgvStatus("AGV-P02", null, null, null, null, false, 50, null, List.of(), List.of(),
                0, 0, true, 1, T0, T0);

        Alert alert = save(rules.onAgv(lost, null, T0)).getFirst();

        assertThat(alert.targetKind()).isEqualTo(TargetKind.AGV);
        assertThat(alert.type()).isEqualTo(AlertType.COMM_LOST);
        assertThat(alert.level()).isEqualTo(AlertLevel.WARNING);
    }

    // ---- AGV 통신 끊김 보강 (T3-61) ----

    // 장비 시각(last_ts)·서버 수신 시각(last_received_at)·경보 시각을 서로 다르게 둔다. T0 = 2026-11-16T09:00:00Z = 18:00:00 KST
    private static final Instant DEVICE_TS = T0.minusSeconds(40);   // 17:59:20 KST
    private static final Instant RECEIVED = T0.plusSeconds(1);      // 18:00:01 KST
    private static final Instant DETECTED = T0.plusSeconds(6);      // 18:00:06 KST (5초 뒤 끊김 판정)
    private static final Load BODY = new Load("PV5-261116-0003", "BODY");

    private static AgvStatus lostAgv(String node, String orderId, List<Load> loads, Integer remainingNodes) {
        return new AgvStatus("AGV-B01", 30.0, 38.8, 1.57, node, true, 64.5, orderId, loads, List.of(),
                remainingNodes, remainingNodes, true, 7, DEVICE_TS, RECEIVED);
    }

    private static AgvStatus okAgv() {
        return new AgvStatus("AGV-B01", 30.0, 38.8, 1.57, "D_S2", false, 64.5, "T-000123", List.of(BODY),
                List.of(), 0, 0, false, 8, DEVICE_TS, DETECTED.plusSeconds(3));
    }

    private static FmsTask task(String status, String agvId) {
        return new FmsTask("T-000123", "BODY_TRANSFER", status, "PV5-261116-0003", "PLAN-261116-01", 3, "CARGO",
                1, "ST-BF-OUT", "ST-S2-N", agvId, 48, null, 5, T0, T0);
    }

    private static List<String> codes(List<AlertNote> notes) {
        return notes.stream().map(AlertNote::code).toList();
    }

    private static String message(List<AlertNote> notes, String code) {
        return notes.stream().filter(n -> n.code().equals(code)).findFirst().orElseThrow().message();
    }

    @Test
    void 운반_중_끊김은_마지막_노드_서버_수신_시각_차체_task_단계_현장_확인_안내가_나온다() {
        Alert alert = save(rules.onAgv(lostAgv("N-BF-OUT", "T-000123", List.of(BODY), 2),
                task("TO_DROPOFF", "AGV-B01"), DETECTED)).getFirst();

        assertThat(alert.type()).isEqualTo(AlertType.COMM_LOST);
        assertThat(alert.level()).isEqualTo(AlertLevel.WARNING);
        assertThat(codes(alert.causes())).containsExactly("COMM_LOST", "AGV_LAST_NODE", "AGV_TRANSFER", "AGV_LOAD");
        // 서버가 마지막으로 받은 시각(18:00:01). 장비 시각(17:59:20)·경보 시각(18:00:06)이 아니다
        assertThat(message(alert.causes(), "COMM_LOST"))
                .isEqualTo("AGV-B01 신호 없음 · 서버 마지막 수신 18:00:01")
                .doesNotContain("17:59:20", "18:00:06");
        assertThat(message(alert.causes(), "AGV_LAST_NODE")).isEqualTo("끊기기 직전 위치: 노드 N-BF-OUT");
        assertThat(message(alert.causes(), "AGV_TRANSFER")).isEqualTo(
                "끊기기 직전 작업: 운반 중 T-000123 · 단계 TO_DROPOFF · 남은 노드 2 · 작업 차체 PV5-261116-0003");
        assertThat(message(alert.causes(), "AGV_LOAD")).isEqualTo("끊기기 직전 적재(AGV 보고): 차체 PV5-261116-0003");
        assertThat(alert.actions()).singleElement().satisfies(a -> {
            assertThat(a.code()).isEqualTo("FIELD_CHECK");
            assertThat(a.message()).startsWith("현장 확인 필요: AGV-B01").contains("노드 N-BF-OUT", "T-000123");
        });
    }

    @Test
    void 완료된_order_id만_남은_끊김은_운반_중으로_쓰지_않는다() {
        // 작업은 COMPLETED. AGV가 남은 노드를 아직 보고했더라도 끝난 작업이다
        Alert alert = save(rules.onAgv(lostAgv("D_S2", "T-000123", List.of(), 1),
                task("COMPLETED", "AGV-B01"), DETECTED)).getFirst();

        assertThat(codes(alert.causes())).contains("AGV_NO_TRANSFER").doesNotContain("AGV_TRANSFER");
        assertThat(message(alert.causes(), "AGV_NO_TRANSFER"))
                .isEqualTo("끊기기 직전 작업: 운반 중 아님 (마지막 작업 T-000123 COMPLETED)");
        assertThat(message(alert.causes(), "AGV_LOAD")).endsWith("없음");
        assertThat(alert.actions().getFirst().message()).doesNotContain("운반");
    }

    @Test
    void task가_보관_시간이_지나_빠졌고_남은_노드가_0이면_운반_중_아님() {
        Alert alert = save(rules.onAgv(lostAgv("D_S2", "T-000123", List.of(), 0), null, DETECTED)).getFirst();

        assertThat(message(alert.causes(), "AGV_NO_TRANSFER")).contains("운반 중 아님", "T-000123");
    }

    @Test
    void 주문이_없는_AGV의_끊김은_운반_없음() {
        Alert alert = save(rules.onAgv(lostAgv("CH_1", null, List.of(), null), null, DETECTED)).getFirst();

        assertThat(message(alert.causes(), "AGV_NO_TRANSFER")).isEqualTo("끊기기 직전 작업: 운반 중 아님 (AGV가 받은 주문 없음)");
    }

    @Test
    void 작업이_안_끝났어도_AGV가_노드를_모두_지났으면_확인_불가로_쓴다() {
        Alert alert = save(rules.onAgv(lostAgv("D_S2", "T-000123", List.of(BODY), 0),
                task("UNLOADING", "AGV-B01"), DETECTED)).getFirst();

        assertThat(codes(alert.causes())).contains("AGV_TASK_UNKNOWN").doesNotContain("AGV_TRANSFER");
        assertThat(message(alert.causes(), "AGV_TASK_UNKNOWN")).contains("진행 여부 확인 불가", "UNLOADING",
                "주문 노드를 모두 지남");
        assertThat(alert.actions().getFirst().message()).contains("운반 작업 진행 여부 확인");
    }

    @Test
    void 위치를_모르고_작업_정보도_없으면_아는_것만_쓰고_현장_확인을_안내한다() {
        AgvStatus noPosition = new AgvStatus("AGV-B01", null, null, null, null, false, 50, "T-000999",
                List.of(BODY), List.of(), null, null, true, 3, DEVICE_TS, RECEIVED);

        Alert alert = save(rules.onAgv(noPosition, null, DETECTED)).getFirst();

        assertThat(message(alert.causes(), "COMM_LOST")).contains("18:00:01");
        assertThat(message(alert.causes(), "AGV_LAST_NODE")).isEqualTo("끊기기 직전 위치: 모름");
        assertThat(message(alert.causes(), "AGV_TASK_UNKNOWN"))
                .isEqualTo("끊기기 직전 작업: 확인 불가 (주문 T-000999의 FMS 작업 정보 없음 · 남은 노드 모름)");
        assertThat(message(alert.causes(), "AGV_LOAD")).contains("차체 PV5-261116-0003");
        assertThat(alert.actions().getFirst().message())
                .isEqualTo("현장 확인 필요: AGV-B01 마지막 위치 모름 · 현장에서 AGV를 찾아 확인 · 운반 작업 진행 여부 확인");
    }

    @Test
    void 노드는_없고_좌표만_있으면_좌표를_쓴다() {
        Alert alert = save(rules.onAgv(lostAgv(null, null, List.of(), null), null, DETECTED)).getFirst();

        assertThat(message(alert.causes(), "AGV_LAST_NODE")).isEqualTo("끊기기 직전 위치: 노드 모름 (좌표 x=30.0 y=38.8)");
    }

    @Test
    void task가_다른_AGV에_배정돼_있으면_운반_중으로_쓰지_않는다() {
        Alert alert = save(rules.onAgv(lostAgv("N-BF-OUT", "T-000123", List.of(), 2),
                task("TO_PICKUP", "AGV-B02"), DETECTED)).getFirst();

        assertThat(message(alert.causes(), "AGV_TASK_UNKNOWN")).contains("AGV-B02에 배정됨");
    }

    @Test
    void 작업_차체를_모르면_모름으로_쓴다() {
        FmsTask noBody = new FmsTask("T-000123", "BODY_TRANSFER", "TO_PICKUP", null, "PLAN-261116-01", 3, "CARGO",
                1, "ST-BF-OUT", null, "AGV-B01", 48, null, 5, T0, T0);

        Alert alert = save(rules.onAgv(lostAgv("N-BF-OUT", "T-000123", List.of(), 3), noBody, DETECTED)).getFirst();

        assertThat(message(alert.causes(), "AGV_TRANSFER")).endsWith("작업 차체 모름");
        assertThat(message(alert.causes(), "AGV_LOAD")).endsWith("없음"); // 싣기 전: 작업 차체와 적재를 나눠 쓴다
    }

    @Test
    void 같은_끊김이_반복돼도_경보는_한_건이고_정상_state를_받으면_해제된다() {
        AgvStatus lost = lostAgv("N-BF-OUT", "T-000123", List.of(BODY), 2);
        Alert open = save(rules.onAgv(lost, task("TO_DROPOFF", "AGV-B01"), DETECTED)).getFirst();

        // 다시 와도(재시작 뒤 판정 등) 보낼 것이 없다. 끊긴 뒤 FMS가 바꾼 정보로 "직전" 문구를 덮어쓰지 않는다
        assertThat(rules.onAgv(lost, task("TO_DROPOFF", "AGV-B01"), DETECTED.plusSeconds(1))).isEmpty();
        assertThat(rules.onAgv(lost, task("CANCELLED", "AGV-B02"), DETECTED.plusSeconds(2))).isEmpty();
        assertThat(book.all()).singleElement().extracting(Alert::causes).isEqualTo(open.causes());

        List<Alert> cleared = save(rules.onAgv(okAgv(), null, DETECTED.plusSeconds(3)));
        assertThat(cleared).singleElement().satisfies(a -> {
            assertThat(a.status()).isEqualTo(AlertStatus.CLEARED);
            assertThat(a.id()).isEqualTo(open.id());
        });
        assertThat(book.all()).isEmpty();
        assertThat(rules.onAgv(okAgv(), null, DETECTED.plusSeconds(4))).isEmpty(); // 정상이 계속 와도 보낼 것 없음
    }

    @Test
    void 확인한_끊김_경보도_반복으로_다시_열리지_않는다() {
        AgvStatus lost = lostAgv("N-BF-OUT", "T-000123", List.of(BODY), 2);
        Alert open = save(rules.onAgv(lost, null, DETECTED)).getFirst();
        book.put(open.acknowledge("12345678", DETECTED.plusSeconds(1)));

        assertThat(rules.onAgv(lost, null, DETECTED.plusSeconds(2))).isEmpty();
        assertThat(book.all()).singleElement().extracting(Alert::status).isEqualTo(AlertStatus.ACKED);
    }
}
