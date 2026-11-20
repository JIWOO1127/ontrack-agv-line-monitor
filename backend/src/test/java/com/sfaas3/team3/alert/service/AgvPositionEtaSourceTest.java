package com.sfaas3.team3.alert.service;

import static com.sfaas3.team3.alert.support.AlertFixtures.T0;
import static com.sfaas3.team3.alert.support.AlertFixtures.agvState;
import static org.assertj.core.api.Assertions.assertThat;

import com.sfaas3.team3.alert.domain.Alert;
import com.sfaas3.team3.alert.domain.AlertLevel;
import com.sfaas3.team3.alert.domain.AlertNote;
import com.sfaas3.team3.alert.support.AlertFixtures;
import com.sfaas3.team3.tracking.dto.AgvStateMessage.Load;
import com.sfaas3.team3.tracking.repository.InMemoryCurrentStateStore;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * 쉬는 차체 AGV 판정 (decision D-064). orderId는 보지 않는다:
 * VDA 5050은 주문을 끝낸 뒤에도 orderId를 남기고, FMS·AGV 시뮬레이터도 바로 비우지 않는다.
 * 작업 중 = nodeStates·edgeStates가 남아 있음, 또는 주행 중, 또는 짐을 싣고 있음.
 * 위치는 대기 장소 D_WB(BF까지 18초).
 */
class AgvPositionEtaSourceTest {

    private final InMemoryCurrentStateStore store = new InMemoryCurrentStateStore();
    private final AlertBook book = new AlertBook();
    private final AgvPositionEtaSource source =
            new AgvPositionEtaSource(store, AlertFixtures.master(), AlertFixtures.settings(), book);

    /** AGV_STALLED가 T0+25초에 열려 있고, 멈춤 시작은 T0+5초(18:00:05 KST) */
    private void stalled(String agvId, AlertNote action) {
        book.put(Alert.open(AgvStallJudge.key(agvId), AlertLevel.WARNING,
                List.of(new AlertNote("AGV_STALLED", agvId + " 진행 없음")), List.of(action), T0.plusSeconds(5),
                T0.plusSeconds(25)).withId(1));
    }

    @Test
    void 진행_없음_AGV는_쉬는_AGV로_세지_않고_진행_없음으로_세고_위치와_시작_시각을_적는다() {
        agvState(store, "AGV-B04", "D_WB", "T-000123", false, List.of(), 0, 0); // 모양은 쉬는 AGV (11/18 B04)
        AlertNote callFms = new AlertNote(AlertNote.CALL_FMS, "FMS 담당 호출: AGV-B04 작업 상태 불일치");
        stalled("AGV-B04", callFms);

        EtaSource.AgvEta eta = source.etaToBf(T0.plusSeconds(80));

        assertThat(eta.seconds()).isInfinite();
        assertThat(eta.summary()).contains("쉬는 차체 AGV 없음", "진행 없음 1대")
                .endsWith(" · 진행 없음: AGV-B04(D_WB, 18:00:05부터)"); // since_at
        assertThat(eta.stalledActions()).containsExactly(callFms); // 조치는 AGV_STALLED의 사람 할 일
    }

    @Test
    void 진행_없음이_없으면_조치를_넘기지_않는다() {
        agvState(store, "AGV-B01", "D_WB", "T-000123", false, List.of(), 0, 0);

        assertThat(source.etaToBf(T0).stalledActions()).isEmpty();
    }

    @Test
    void 일을_끝낸_뒤_orderId가_남아도_nodeStates_edgeStates가_비면_쉬는_AGV다() {
        agvState(store, "AGV-B01", "D_WB", "T-000123", false, List.of(), 0, 0);

        EtaSource.AgvEta eta = source.etaToBf(T0);

        assertThat(eta.seconds()).isEqualTo(18);
        assertThat(eta.agvId()).isEqualTo("AGV-B01");
    }

    @Test
    void nodeStates가_남아_있으면_작업_중이다() {
        agvState(store, "AGV-B01", "D_WB", "T-000123", false, List.of(), 3, 0);

        assertThat(source.etaToBf(T0).seconds()).isInfinite();
        assertThat(source.etaToBf(T0).summary()).contains("작업 중 1대");
    }

    @Test
    void edgeStates만_남아_있어도_작업_중이다() {
        agvState(store, "AGV-B01", "D_WB", "T-000123", false, List.of(), 0, 1);

        assertThat(source.etaToBf(T0).seconds()).isInfinite();
    }

    @Test
    void 주행_중이면_남은_노드가_없어도_작업_중이다() {
        agvState(store, "AGV-B01", "D_WB", "", true, List.of(), 0, 0);

        assertThat(source.etaToBf(T0).seconds()).isInfinite();
    }

    @Test
    void 짐을_싣고_있으면_작업_중이다() {
        agvState(store, "AGV-B01", "D_WB", "", false, List.of(new Load("PV5-261116-0003", "BODY")), 0, 0);

        assertThat(source.etaToBf(T0).seconds()).isInfinite();
    }

    @Test
    void 남은_노드_수를_모르면_쉬는_것으로_세지_않는다() {
        // 재시작 복구 직후: DB에는 남은 노드 수가 없다. 다음 state(1초 안)를 받을 때까지 모름
        agvState(store, "AGV-B01", "D_WB", "", false, List.of(), null, null);

        EtaSource.AgvEta eta = source.etaToBf(T0);

        assertThat(eta.seconds()).isInfinite();
        assertThat(eta.summary()).contains("쉬는 차체 AGV 없음", "작업 여부 모름 1대");
    }

    @Test
    void 쉬는_AGV가_여럿이면_BF에_가장_가까운_것() {
        agvState(store, "AGV-B01", "D_S1", "T-000120", false, List.of(), 0, 0);  // 94초
        agvState(store, "AGV-B02", "D_CHB1", "T-000121", false, List.of(), 0, 0); // 16초
        agvState(store, "AGV-B03", "D_BF", "T-000122", false, List.of(), 1, 1);   // 0초지만 작업 중

        EtaSource.AgvEta eta = source.etaToBf(T0);

        assertThat(eta.agvId()).isEqualTo("AGV-B02");
        assertThat(eta.seconds()).isEqualTo(16);
    }

    // ---- 모름 표시 (T3-87 4번 UNKNOWN). 통신 끊김은 후보에서 빼지만 확정 불가가 아니다(승재 11/20) ----

    @Test
    void 쉬는_AGV가_없고_모두_확정이면_모름이_아니다() {
        busyAll();

        EtaSource.AgvEta eta = source.etaToBf(T0);

        assertThat(eta.seconds()).isInfinite();
        assertThat(eta.unknown()).isFalse();
    }

    @Test
    void 통신_끊김_AGV가_있으면_후보에서_빼고_모름으로_본다() {
        busyAll();
        AlertFixtures.agv(store, "AGV-B04", "D_WB", "", List.of(), 80, true);

        EtaSource.AgvEta eta = source.etaToBf(T0);

        assertThat(eta.seconds()).isInfinite(); // 후보로는 쓰지 않는다
        assertThat(eta.unknown()).isTrue();
    }

    @Test
    void 받은_적_없음_작업_여부_모름_위치_모름도_모름이다() {
        agvState(store, "AGV-B01", "D_WB", "T-1", false, List.of(), 2, 1);
        agvState(store, "AGV-B02", "D_WB", "T-2", false, List.of(), 2, 1);
        agvState(store, "AGV-B03", "D_WB", "T-3", false, List.of(), 2, 1);
        assertThat(source.etaToBf(T0).unknown()).as("받은 적 없음").isTrue();

        agvState(store, "AGV-B04", "D_WB", "", false, List.of(), null, null);
        assertThat(source.etaToBf(T0).unknown()).as("작업 여부 모름").isTrue();

        agvState(store, "AGV-B04", "N_MID", "", false, List.of(), 0, 0); // 스테이션이 아닌 노드
        assertThat(source.etaToBf(T0).unknown()).as("위치 모름").isTrue();
    }

    @Test
    void 쉬는_AGV가_있으면_다른_AGV를_몰라도_모름이_아니다() {
        agvState(store, "AGV-B01", "D_WB", "", false, List.of(), 0, 0); // 쉬는 AGV, 18초

        EtaSource.AgvEta eta = source.etaToBf(T0);

        assertThat(eta.seconds()).isEqualTo(18);
        assertThat(eta.unknown()).isFalse();
    }

    @Test
    void 진행_없음과_충전_필요는_확정_불가다() {
        agvState(store, "AGV-B01", "D_WB", "T-1", false, List.of(), 2, 1);
        agvState(store, "AGV-B02", "D_WB", "T-2", false, List.of(), 2, 1);
        AlertFixtures.agv(store, "AGV-B03", "D_WB", "", List.of(), 15, false); // 충전 필요
        agvState(store, "AGV-B04", "D_WB", "T-4", false, List.of(), 0, 0);
        stalled("AGV-B04", new AlertNote(AlertNote.CALL_FMS, "FMS 담당 호출"));

        assertThat(source.etaToBf(T0.plusSeconds(80)).unknown()).isFalse();
    }

    /** 차체 AGV 4대 모두 작업 중(확정) */
    private void busyAll() {
        for (String id : List.of("AGV-B01", "AGV-B02", "AGV-B03", "AGV-B04")) {
            agvState(store, id, "D_WB", "T-" + id, false, List.of(), 2, 1);
        }
    }
}
