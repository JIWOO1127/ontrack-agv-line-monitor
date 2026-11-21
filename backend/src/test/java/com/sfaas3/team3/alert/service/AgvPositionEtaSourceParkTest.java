package com.sfaas3.team3.alert.service;

import static com.sfaas3.team3.alert.support.AlertFixtures.T0;
import static org.assertj.core.api.Assertions.assertThat;

import com.sfaas3.team3.alert.domain.Alert;
import com.sfaas3.team3.alert.domain.AlertLevel;
import com.sfaas3.team3.alert.domain.AlertMasterData;
import com.sfaas3.team3.alert.domain.AlertNote;
import com.sfaas3.team3.alert.support.AlertFixtures;
import com.sfaas3.team3.tracking.domain.AgvStatus;
import com.sfaas3.team3.tracking.domain.FmsTask;
import com.sfaas3.team3.tracking.dto.AgvStateMessage.Load;
import com.sfaas3.team3.tracking.repository.InMemoryCurrentStateStore;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * T3-98: FMS가 일 없는 AGV를 대기 자리로 보내는 order(PARK-…, T3-92)로 달리는 AGV는 FMS가 취소해서 바로 쓸 수 있다.
 * 그래서 task가 없고 짐이 없으면 "작업 중"이 아니라 쉬는 차체 AGV 후보로 센다.
 * 위치: 멈춰 있으면 lastNodeId의 시간, 달리는 중이면 다음 노드 시간 + 지금 간선 시간(길게 잡는 쪽).
 *
 * <p>시간(초)은 이 시험용 값: 통로 노드 V_S4 44, V_Q1 25, 간선 V_S4–V_Q1 19. 스테이션 노드는 AlertFixtures 거리표 값
 * (D_WB 18, D_S1 94).
 */
class AgvPositionEtaSourceParkTest {

    private static final AlertMasterData AISLE = AlertFixtures.master().withAisleTimes(
            Map.of("V_S4", 44.0, "V_Q1", 25.0),
            Map.of(AlertMasterData.edgeKey("V_S4", "V_Q1"), 19.0));

    private final InMemoryCurrentStateStore store = new InMemoryCurrentStateStore();
    private final AlertBook book = new AlertBook();
    private final AgvPositionEtaSource source =
            new AgvPositionEtaSource(store, AISLE, AlertFixtures.settings(), book);

    /** orderId, 위치, 다음 노드, 주행 여부, 배터리, 짐. 다음 노드가 있으면 남은 노드·엣지가 있다 */
    private void agv(String agvId, String orderId, String last, String next, boolean driving, double battery,
                     List<Load> loads, boolean commLost) {
        store.putAgv(new AgvStatus(agvId, 0.0, 0.0, 0.0, last, driving, battery, orderId, loads, List.of(),
                next == null ? 0 : 2, next == null ? 0 : 1, commLost, 1, T0, T0, next));
    }

    private void parking(String agvId, String last, String next, boolean driving) {
        agv(agvId, "PARK-" + agvId + "-1-1", last, next, driving, 80, List.of(), false);
    }

    private void task(String taskId, String agvId, String status) {
        store.putTask(new FmsTask(taskId, "BODY_TRANSFER", status, "PV5-261120-0001", "PLAN-261120-01", 1, "CARGO",
                1, "ST-BF-OUT", "ST-S2-N", null, null, agvId, 60, null, 1, T0, T0));
    }

    // ---- 1. 복귀 중 = 쉬는 AGV, 달리는 중이면 다음 노드 시간 + 간선 시간 ----
    @Test
    void 복귀_중_AGV는_쉬는_AGV로_세고_달리는_중이면_다음_노드_시간에_지금_간선_시간을_더한다() {
        parking("AGV-B02", "V_S4", "V_Q1", true);

        EtaSource.AgvEta eta = source.etaToBf(T0);

        assertThat(eta.seconds()).isEqualTo(44.0); // V_Q1 25 + 간선 V_S4–V_Q1 19
        assertThat(eta.agvId()).isEqualTo("AGV-B02");
        assertThat(eta.unknown()).isFalse();
        assertThat(eta.summary()).startsWith("가장 가까운 쉬는 차체 AGV: AGV-B02 44초 (복귀 중)")
                .doesNotContain("작업 중");
    }

    // ---- 2·3. task 가 남아 있으면 작업 중, 모두 끝났으면 쉬는 AGV ----
    @Test
    void 복귀_order라도_그_AGV에_끝나지_않은_task가_있으면_작업_중이다() {
        parking("AGV-B02", "V_S4", "V_Q1", true);
        task("PLAN-261120-01-1-1-L1", "AGV-B02", "TO_PICKUP");

        EtaSource.AgvEta eta = source.etaToBf(T0);

        assertThat(eta.seconds()).isInfinite();
        assertThat(eta.summary()).contains("쉬는 차체 AGV 없음", "작업 중 1대");
    }

    @Test
    void 그_AGV의_task가_모두_끝났으면_복귀_중_AGV는_쉬는_AGV다() {
        parking("AGV-B02", "V_S4", "V_Q1", true);
        task("PLAN-261120-01-1-1-L1", "AGV-B02", "COMPLETED");
        task("PLAN-261120-01-2-1-L1", "AGV-B03", "TO_PICKUP"); // 다른 AGV 의 task 는 상관없다

        assertThat(source.etaToBf(T0).seconds()).isEqualTo(44.0);
    }

    // ---- 4. 충전 이동은 지금처럼 작업 중 ----
    @Test
    void task_없이_충전_order로_달리는_AGV는_지금처럼_작업_중이다() {
        agv("AGV-B02", "CHG-AGV-B02-1-1", "V_S4", "V_Q1", true, 80, List.of(), false);

        EtaSource.AgvEta eta = source.etaToBf(T0);

        assertThat(eta.seconds()).isInfinite();
        assertThat(eta.summary()).contains("작업 중 1대");
    }

    // ---- 5·6·7. 배터리·짐·끊김·진행 없음은 지금처럼 ----
    @Test
    void 복귀_중이어도_배터리가_기준_아래면_충전_필요다() {
        agv("AGV-B02", "PARK-AGV-B02-1-1", "V_S4", "V_Q1", true, 15, List.of(), false);

        assertThat(source.etaToBf(T0).summary()).contains("쉬는 차체 AGV 없음", "충전 필요 1대");
    }

    @Test
    void 복귀_order라도_짐이_있으면_작업_중이다() {
        agv("AGV-B02", "PARK-AGV-B02-1-1", "V_S4", "V_Q1", true, 80, List.of(new Load("PV5-1", "BODY")), false);

        assertThat(source.etaToBf(T0).summary()).contains("작업 중 1대");
    }

    @Test
    void 복귀_중이어도_통신이_끊기면_통신_끊김이다() {
        agv("AGV-B02", "PARK-AGV-B02-1-1", "V_S4", "V_Q1", true, 80, List.of(), true);

        EtaSource.AgvEta eta = source.etaToBf(T0);

        assertThat(eta.summary()).contains("통신 끊김 1대");
        assertThat(eta.unknown()).isTrue(); // T3-87: 끊긴 AGV 는 올 수도 있어 판단 불가
    }

    @Test
    void 복귀_중이어도_진행_없음이_열려_있으면_진행_없음이다() {
        parking("AGV-B02", "V_S4", "V_Q1", false);
        book.put(Alert.open(AgvStallJudge.key("AGV-B02"), AlertLevel.WARNING,
                List.of(new AlertNote("AGV_STALLED", "AGV-B02 진행 없음")), List.of(), T0, T0.plusSeconds(20)).withId(1));

        assertThat(source.etaToBf(T0.plusSeconds(30)).summary()).contains("진행 없음 1대");
    }

    // ---- 8. 다음 노드를 모를 때 ----
    @Test
    void 멈춰_있으면_다음_노드를_몰라도_lastNodeId의_시간을_쓴다_통로_노드도() {
        parking("AGV-B02", "V_S4", null, false); // 집이 아닌 곳에서 복귀 order 가 끝났다(취소 등)

        EtaSource.AgvEta eta = source.etaToBf(T0);

        assertThat(eta.seconds()).isEqualTo(44.0); // 통로 노드 V_S4 시간
        assertThat(eta.unknown()).isFalse();
    }

    @Test
    void 멈춰_있으면_다음_노드를_알아도_서_있는_노드의_시간을_쓴다() {
        parking("AGV-B02", "V_Q1", "V_S4", false); // 다음 노드를 거쳐 가면 44 + 19 = 63 이지만 지금 V_Q1 에 서 있다

        assertThat(source.etaToBf(T0).seconds()).isEqualTo(25.0);
    }

    @Test
    void 달리는_중인데_다음_노드가_없으면_위치_모름이다() {
        parking("AGV-B02", "V_S4", null, true);

        EtaSource.AgvEta eta = source.etaToBf(T0);

        assertThat(eta.seconds()).isInfinite();
        assertThat(eta.summary()).contains("쉬는 차체 AGV 없음", "위치 모름 1대");
        assertThat(eta.unknown()).isTrue(); // T3-87: 위치를 몰라 판단 불가
    }

    @Test
    void 달리는_중인데_간선_시간을_모르면_위치_모름이다() {
        parking("AGV-B02", "V_S4", "V_X", true); // 기준정보에 없는 다음 노드

        assertThat(source.etaToBf(T0).summary()).contains("위치 모름 1대");
    }

    // ---- 9. 집에 있는 쉬는 AGV 와 비교, 같은 판단 두 번 ----
    @Test
    void 집에_있는_쉬는_AGV가_더_가까우면_그_AGV를_고르고_복귀_중_표시를_붙이지_않는다() {
        AlertFixtures.idleAgv(store, "AGV-B01", "D_WB"); // 18초
        parking("AGV-B02", "V_S4", "V_Q1", true);       // 44초

        EtaSource.AgvEta eta = source.etaToBf(T0);

        assertThat(eta.agvId()).isEqualTo("AGV-B01");
        assertThat(eta.seconds()).isEqualTo(18.0);
        assertThat(eta.summary()).startsWith("가장 가까운 쉬는 차체 AGV: AGV-B01 18초").doesNotContain("복귀 중");
    }

    @Test
    void 복귀_중_AGV가_더_가까우면_그_AGV를_고르고_같은_판단을_두_번_해도_같다() {
        AlertFixtures.idleAgv(store, "AGV-B01", "D_S1"); // 94초
        parking("AGV-B02", "V_Q1", null, false);         // 25초

        EtaSource.AgvEta first = source.etaToBf(T0);
        EtaSource.AgvEta second = source.etaToBf(T0);

        assertThat(first.agvId()).isEqualTo("AGV-B02");
        assertThat(first.seconds()).isEqualTo(25.0);
        assertThat(first.summary()).startsWith("가장 가까운 쉬는 차체 AGV: AGV-B02 25초 (복귀 중)");
        assertThat(second).isEqualTo(first);
    }
}
