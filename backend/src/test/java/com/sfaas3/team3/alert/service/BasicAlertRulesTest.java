package com.sfaas3.team3.alert.service;

import static com.sfaas3.team3.alert.support.AlertFixtures.T0;
import static org.assertj.core.api.Assertions.assertThat;

import com.sfaas3.team3.alert.domain.Alert;
import com.sfaas3.team3.alert.domain.AlertLevel;
import com.sfaas3.team3.alert.domain.AlertStatus;
import com.sfaas3.team3.alert.domain.AlertType;
import com.sfaas3.team3.alert.domain.TargetKind;
import com.sfaas3.team3.tracking.domain.AgvStatus;
import com.sfaas3.team3.tracking.domain.EquipState;
import com.sfaas3.team3.tracking.domain.EquipmentState;
import com.sfaas3.team3.tracking.domain.LineCondition;
import com.sfaas3.team3.tracking.domain.LineState;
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

        Alert alert = save(rules.onAgv(lost, T0)).getFirst();

        assertThat(alert.targetKind()).isEqualTo(TargetKind.AGV);
        assertThat(alert.type()).isEqualTo(AlertType.COMM_LOST);
    }
}
