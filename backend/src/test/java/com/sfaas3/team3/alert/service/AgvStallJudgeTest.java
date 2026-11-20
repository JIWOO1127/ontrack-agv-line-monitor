package com.sfaas3.team3.alert.service;

import static com.sfaas3.team3.alert.support.AlertFixtures.T0;
import static org.assertj.core.api.Assertions.assertThat;

import com.sfaas3.team3.alert.domain.Alert;
import com.sfaas3.team3.alert.domain.AlertLevel;
import com.sfaas3.team3.alert.domain.AlertNote;
import com.sfaas3.team3.alert.domain.AlertStatus;
import com.sfaas3.team3.alert.domain.AlertType;
import com.sfaas3.team3.alert.domain.TargetKind;
import com.sfaas3.team3.alert.support.AlertFixtures;
import com.sfaas3.team3.tracking.domain.AgvStatus;
import com.sfaas3.team3.tracking.domain.FmsTask;
import com.sfaas3.team3.tracking.dto.AgvStateMessage.AgvError;
import com.sfaas3.team3.tracking.repository.InMemoryCurrentStateStore;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * AGV 진행 없음(AGV_STALLED, T3-75). 판정 시간 20초, 충전 진입 20% (AlertFixtures.settings()).
 * 입력은 11/18 T3-24 F의 AGV-B04 모양을 손으로 만든 값이다. T0 = 18:00:00 KST.
 */
class AgvStallJudgeTest {

    private static final String AGV = "AGV-B04";
    private static final String ORDER = "T-000123";
    private static final Alert.Key KEY = new Alert.Key(AlertType.AGV_STALLED, TargetKind.AGV, AGV);
    private static final AgvError OBSTACLE = new AgvError("obstacle", "WARNING", "front blocked");

    private final InMemoryCurrentStateStore store = new InMemoryCurrentStateStore();
    private final AlertBook book = new AlertBook();
    private final AgvStallJudge judge = new AgvStallJudge(book, store, AlertFixtures.settings());
    private long nextId = 1;

    /** second초에 판정하고, 저장한 것처럼 id를 붙여 book에 넣는다 */
    private List<Alert> judgeAt(long second) {
        List<Alert> saved = judge.judge(T0.plusSeconds(second)).stream()
                .map(a -> a.id() == null ? a.withId(nextId++) : a).toList();
        saved.forEach(book::put);
        return saved;
    }

    private void agv(String node, boolean driving, Integer remainingNodes, double battery, List<AgvError> errors,
                     boolean commLost) {
        store.putAgv(new AgvStatus(AGV, 0.0, 0.0, 0.0, node, driving, battery, ORDER, List.of(), errors,
                remainingNodes, remainingNodes, commLost, 1, T0, T0));
    }

    /** 서 있음, 배터리 80%, 오류 없음, 통신 정상 */
    private void stopped(String node, Integer remainingNodes) {
        agv(node, false, remainingNodes, 80, List.of(), false);
    }

    private void task(String status, String agvId) {
        store.putTask(new FmsTask(ORDER, "BODY_TRANSFER", status, "PV5-261118-0007", "PLAN-261118-01", 7, "CARGO",
                1, "ST-WAIT-B", "ST-BF-OUT", agvId, null, null, 1, T0, T0));
    }

    // ---- 규칙 ① 작업 상태 불일치 (남은 노드 0) ----

    @Test
    void 규칙1_주문을_끝내고_서_있는데_작업이_TO_PICKUP이면_20초에_열리고_FMS_담당_호출() {
        stopped("D_Q1", 0);
        task("TO_PICKUP", AGV);

        assertThat(judgeAt(0)).isEmpty();
        assertThat(judgeAt(19)).isEmpty();
        List<Alert> opened = judgeAt(20);

        assertThat(opened).hasSize(1);
        Alert a = opened.getFirst();
        assertThat(a.key()).isEqualTo(KEY);
        assertThat(a.level()).isEqualTo(AlertLevel.WARNING);
        assertThat(a.status()).isEqualTo(AlertStatus.OPEN);
        assertThat(a.sinceAt()).isEqualTo(T0); // 멈춤 시작 시각 (화면이 경과 시간을 계산)
        assertThat(a.causes()).containsExactly(new AlertNote("AGV_STALLED",
                "AGV-B04 진행 없음: 위치 D_Q1, 작업 T-000123(TO_PICKUP), 18:00:00부터 정지"));
        assertThat(a.actions()).containsExactly(new AlertNote(AlertNote.CALL_FMS,
                "FMS 담당 호출: AGV-B04 작업 상태 불일치"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"ASSIGNED", "TO_PICKUP", "TO_DROPOFF"})
    void 이동해야_하는_작업_상태에서_서_있으면_열린다(String status) {
        stopped("D_Q1", 0);
        task(status, AGV);

        judgeAt(0);

        assertThat(judgeAt(20)).extracting(Alert::key).containsExactly(KEY);
    }

    @Test
    void 멈춤_시작_시각은_처음_본_시각이고_연_시각과_다를_수_있다() {
        stopped("D_Q1", 0);
        task("TO_PICKUP", AGV);
        judgeAt(0);

        Alert a = judgeAt(23).getFirst(); // 판정이 늦게 돌아도(예: 3초 밀림) 시작 시각은 그대로

        assertThat(a.sinceAt()).isEqualTo(T0);
        assertThat(a.openedAt()).isEqualTo(T0.plusSeconds(23));
        assertThat(a.causes().getFirst().message()).endsWith("18:00:00부터 정지");
    }

    // ---- 규칙 ② 경로 중간 정지 (남은 노드 있음, 위치 비교 없음) ----

    @Test
    void 규칙2_BF로_가다가_startPause로_서면_20초에_열리고_장애물_확인() {
        stopped("D_WB", 3);
        task("TO_PICKUP", AGV);

        judgeAt(0);
        List<Alert> opened = judgeAt(20);

        assertThat(opened).hasSize(1);
        assertThat(opened.getFirst().causes()).containsExactly(new AlertNote("AGV_STALLED",
                "AGV-B04 진행 없음: 위치 D_WB, 작업 T-000123(TO_PICKUP), 18:00:00부터 정지"));
        assertThat(opened.getFirst().actions()).containsExactly(new AlertNote(AlertNote.OBSTACLE_CHECK,
                "AGV-B04 주변 장애물 확인"));
    }

    @Test
    void 규칙2_stopPause로_다시_달리면_해제() {
        stopped("D_WB", 3);
        task("TO_PICKUP", AGV);
        judgeAt(0);
        judgeAt(20);

        agv("D_WB", true, 3, 80, List.of(), false); // 주행 재개
        List<Alert> cleared = judgeAt(21);

        assertThat(cleared).hasSize(1);
        assertThat(cleared.getFirst().status()).isEqualTo(AlertStatus.CLEARED);
        assertThat(book.active(KEY)).isEmpty();
    }

    @Test
    void 경로_중간_정상_정차는_판정_시간보다_짧아_열리지_않는다() {
        task("TO_PICKUP", AGV);
        stopped("D_WB", 3);
        judgeAt(0);
        agv("D_WB", true, 3, 80, List.of(), false);
        judgeAt(5); // 11/18 측정: 경로 중간 정차 최대 5.0초
        stopped("D_N1", 2);
        judgeAt(10);

        assertThat(judgeAt(25)).isEmpty(); // 다시 선 10초부터 15초째
    }

    // ---- 열리지 않는 경우 ----

    @ParameterizedTest
    @ValueSource(strings = {"LOADING", "UNLOADING", "COMPLETED"})
    void 싣고_내리는_중이거나_작업이_끝나_서_있으면_열리지_않는다(String status) {
        stopped("D_BF", 0);
        task(status, AGV);

        judgeAt(0);

        assertThat(judgeAt(600)).isEmpty();
    }

    @Test
    void 작업_없이_서_있으면_충전_중이어도_열리지_않는다() {
        stopped("D_CH1", 0); // order T-000123의 FMS 작업 없음

        judgeAt(0);

        assertThat(judgeAt(600)).isEmpty();
    }

    @Test
    void 남은_노드를_모르면_열리지_않는다() {
        stopped("D_Q1", null);
        task("TO_PICKUP", AGV);

        judgeAt(0);

        assertThat(judgeAt(60)).isEmpty();
    }

    @Test
    void 작업이_다른_AGV에_배정돼_있으면_열리지_않는다() {
        stopped("D_Q1", 0);
        task("TO_PICKUP", "AGV-B01");

        judgeAt(0);

        assertThat(judgeAt(60)).isEmpty();
    }

    // ---- 반복·해제 ----

    @Test
    void 같은_상태가_이어지면_한_번만_열린다() {
        stopped("D_Q1", 0);
        task("TO_PICKUP", AGV);
        judgeAt(0);
        judgeAt(20);

        assertThat(judgeAt(21)).isEmpty();
        assertThat(judgeAt(300)).isEmpty();
    }

    @Test
    void 작업_상태가_바뀌면_해제하고_처음부터_다시_센다() {
        stopped("D_Q1", 0);
        task("TO_PICKUP", AGV);
        judgeAt(0);
        judgeAt(20);

        task("TO_DROPOFF", AGV);
        assertThat(judgeAt(21)).extracting(Alert::status).containsExactly(AlertStatus.CLEARED);
        assertThat(judgeAt(40)).isEmpty();
        assertThat(judgeAt(41)).extracting(Alert::key).containsExactly(KEY);
    }

    @Test
    void 남은_노드가_바뀌어_규칙이_바뀌면_해제() {
        stopped("D_N1", 1);
        task("TO_PICKUP", AGV);
        judgeAt(0);
        judgeAt(20);

        stopped("D_Q1", 0);

        assertThat(judgeAt(21)).extracting(Alert::status).containsExactly(AlertStatus.CLEARED);
    }

    @Test
    void 작업이_끝나면_해제() {
        stopped("D_Q1", 0);
        task("TO_PICKUP", AGV);
        judgeAt(0);
        judgeAt(20);

        store.removeTask(ORDER);

        assertThat(judgeAt(21)).extracting(Alert::status).containsExactly(AlertStatus.CLEARED);
    }

    @Test
    void 통신이_끊기면_해제하고_통신_끊김_경보가_맡는다() {
        stopped("D_Q1", 0);
        task("TO_PICKUP", AGV);
        judgeAt(0);
        judgeAt(20);

        agv("D_Q1", false, 0, 80, List.of(), true);
        List<Alert> changed = judgeAt(21);

        assertThat(changed).extracting(Alert::key).containsExactly(KEY); // COMM_LOST는 BasicAlertRules가 연다
        assertThat(changed).extracting(Alert::status).containsExactly(AlertStatus.CLEARED);
    }

    @Test
    void 재시작이나_기준정보_반영으로_판정기가_새로_생겨도_열린_경보를_다시_열거나_바꾸지_않는다() {
        stopped("D_Q1", 0);
        task("TO_PICKUP", AGV);
        judgeAt(0);
        judgeAt(20);

        AgvStallJudge fresh = new AgvStallJudge(book, store, AlertFixtures.settings());

        assertThat(fresh.judge(T0.plusSeconds(25))).isEmpty();
        assertThat(book.active(KEY).orElseThrow().sinceAt()).isEqualTo(T0); // 시작 시각은 DB에서 복구한 값 그대로
    }

    // ---- 조치: 현장 확인이 먼저 ----

    @Test
    void 오류가_있으면_규칙1이어도_현장_확인() {
        agv("D_Q1", false, 0, 80, List.of(OBSTACLE), false);
        task("TO_PICKUP", AGV);
        judgeAt(0);

        assertThat(judgeAt(20).getFirst().actions()).containsExactly(new AlertNote(AgvCommLostNotes.FIELD_CHECK,
                "AGV-B04 현장 확인(D_Q1)"));
    }

    @Test
    void 오류가_있으면_규칙2여도_현장_확인() {
        agv("D_WB", false, 3, 80, List.of(OBSTACLE), false);
        task("TO_PICKUP", AGV);
        judgeAt(0);

        assertThat(judgeAt(20).getFirst().actions()).containsExactly(new AlertNote(AgvCommLostNotes.FIELD_CHECK,
                "AGV-B04 현장 확인(D_WB)"));
    }

    @Test
    void 배터리가_충전_진입_기준_이하면_현장_확인() {
        agv("D_WB", false, 3, 20, List.of(), false); // 충전 진입 기준 20% 이하
        task("TO_PICKUP", AGV);
        judgeAt(0);

        assertThat(judgeAt(20).getFirst().actions()).containsExactly(new AlertNote(AgvCommLostNotes.FIELD_CHECK,
                "AGV-B04 현장 확인(D_WB)"));
    }

    @Test
    void 위치를_모르면_위치_모름으로_쓴다() {
        stopped(null, 0);
        task("TO_PICKUP", AGV);
        judgeAt(0);

        assertThat(judgeAt(20).getFirst().causes().getFirst().message())
                .isEqualTo("AGV-B04 진행 없음: 위치 모름, 작업 T-000123(TO_PICKUP), 18:00:00부터 정지");
    }
}
