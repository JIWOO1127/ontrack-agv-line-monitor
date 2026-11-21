package com.sfaas3.team3.alert.service;

import static com.sfaas3.team3.alert.support.AlertFixtures.T0;
import static com.sfaas3.team3.alert.support.AlertFixtures.agvState;
import static com.sfaas3.team3.alert.support.AlertFixtures.bf;
import static com.sfaas3.team3.alert.support.AlertFixtures.busyAgv;
import static com.sfaas3.team3.alert.support.AlertFixtures.carInBf;
import static com.sfaas3.team3.alert.support.AlertFixtures.carWorking;
import static com.sfaas3.team3.alert.support.AlertFixtures.equipment;
import static com.sfaas3.team3.alert.support.AlertFixtures.idleAgv;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sfaas3.team3.alert.domain.Alert;
import com.sfaas3.team3.alert.domain.AlertEventType;
import com.sfaas3.team3.alert.domain.AlertLevel;
import com.sfaas3.team3.alert.domain.AlertStatus;
import com.sfaas3.team3.alert.domain.AlertType;
import com.sfaas3.team3.alert.domain.MarginState;
import com.sfaas3.team3.alert.dto.AlertResponse;
import com.sfaas3.team3.alert.support.AlertFixtures;
import com.sfaas3.team3.alert.support.InMemoryAlertRepository;
import com.sfaas3.team3.common.exception.BusinessException;
import com.sfaas3.team3.common.exception.ErrorCode;
import com.sfaas3.team3.common.realtime.RealtimeChannels;
import com.sfaas3.team3.tracking.domain.AgvStatus;
import com.sfaas3.team3.tracking.domain.EquipState;
import com.sfaas3.team3.tracking.domain.FmsTask;
import com.sfaas3.team3.tracking.dto.AgvStateMessage.Load;
import com.sfaas3.team3.tracking.domain.LineCondition;
import com.sfaas3.team3.tracking.repository.InMemoryCurrentStateStore;
import com.sfaas3.team3.tracking.service.TrackingChange;
import com.sfaas3.team3.tracking.support.MutableClock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * 경보 서비스: M8 변경 알림·1초 판정 → 저장(메모리 가짜) → /topic/alerts. 시간은 MutableClock.
 */
class AlertServiceTest {

    private final MutableClock clock = new MutableClock(T0);
    private final InMemoryCurrentStateStore store = new InMemoryCurrentStateStore();
    private final InMemoryAlertRepository repository = new InMemoryAlertRepository();
    private final List<Object> published = new ArrayList<>();
    private AlertService service;

    @BeforeEach
    void setUp() {
        service = AlertService.create(repository, (channel, message) -> {
            assertThat(channel).isEqualTo(RealtimeChannels.ALERTS);
            published.add(message);
        }, store, AlertFixtures.settings(), AlertFixtures.master(), clock);
    }

    /**
     * BF 2칸이 찼고 쉬는 차체 AGV가 없다(4대 모두 작업 중, 확정): 여유 무한대 음수 → CRITICAL.
     * 신호가 없는 차체 AGV가 섞이면 확정할 수 없어 UNKNOWN이 된다(T3-87 4번) → 4대 모두 상태를 넣는다
     */
    private void bfFullNoAgv() {
        carWorking(store, "PV5-261116-0010", "CARGO", "M5", clock.instant(), 72);
        carInBf(store, "PV5-261116-0009", "CARGO", clock.instant(), 60);
        busyBodyAgvs("AGV-B01", "AGV-B02", "AGV-B03", "AGV-B04");
        bf(store, LineCondition.RUN, 2);
    }

    /** 이 차체 AGV들을 작업 중(확정)으로 둔다 */
    private void busyBodyAgvs(String... agvIds) {
        for (String agvId : agvIds) {
            busyAgv(store, agvId, "D_WB");
        }
    }

    // ---- 기본 경보 ----

    @Test
    void 설비_FAULT_알림이_오면_EQUIP_FAULT를_저장하고_보낸다() {
        equipment(store, "S2-EQ2", EquipState.FAULT);

        service.onTrackingChange(new TrackingChange(TrackingChange.Kind.EQUIPMENT, "S2-EQ2"));

        assertThat(repository.rows()).singleElement().extracting(Alert::type).isEqualTo(AlertType.EQUIP_FAULT);
        assertThat(published).singleElement().isInstanceOf(AlertResponse.class);
        assertThat(repository.events()).extracting(InMemoryAlertRepository.Event::type)
                .containsExactly(AlertEventType.OPENED);
    }

    @Test
    void 같은_FAULT_알림이_다시_와도_경보는_1건이고_다시_보내지_않는다() {
        equipment(store, "S2-EQ2", EquipState.FAULT);
        TrackingChange change = new TrackingChange(TrackingChange.Kind.EQUIPMENT, "S2-EQ2");

        service.onTrackingChange(change);
        service.onTrackingChange(change);

        assertThat(repository.rows()).hasSize(1);
        assertThat(published).hasSize(1);
    }

    // ---- AGV 통신 끊김 보강 (T3-61) ----

    private void lostAgvWithTask(String taskStatus) {
        store.putTask(new FmsTask("T-000123", "BODY_TRANSFER", taskStatus, "PV5-261116-0003", "PLAN-261116-01", 3,
                "CARGO", 1, "ST-BF-OUT", "ST-S2-N", "AGV-B01", 48, null, 5, T0, T0));
        store.putAgv(new AgvStatus("AGV-B01", 30.0, 38.8, 1.57, "N-BF-OUT", true, 64.5, "T-000123",
                List.of(new Load("PV5-261116-0003", "BODY")), List.of(), 2, 1, true, 7, T0, T0));
    }

    @Test
    void AGV_끊김_알림이_오면_order_id로_찾은_task까지_넣어_저장하고_보내고_정상_state면_해제() {
        lostAgvWithTask("TO_DROPOFF");
        TrackingChange change = new TrackingChange(TrackingChange.Kind.AGV, "AGV-B01");

        service.onTrackingChange(change);
        service.onTrackingChange(change); // 같은 끊김 알림이 다시 와도 1건, 다시 보내지 않음

        assertThat(repository.rows()).singleElement().extracting(Alert::type).isEqualTo(AlertType.COMM_LOST);
        AlertResponse sent = (AlertResponse) published.getFirst();
        assertThat(published).hasSize(1);
        assertThat(sent.level()).isEqualTo("WARNING");
        assertThat(sent.causes()).extracting(AlertResponse.NoteResponse::code)
                .containsExactly("COMM_LOST", "AGV_LAST_NODE", "AGV_TRANSFER", "AGV_LOAD");
        assertThat(sent.causes().get(2).message()).contains("T-000123", "TO_DROPOFF", "PV5-261116-0003");
        assertThat(sent.actions()).extracting(AlertResponse.NoteResponse::code).containsExactly("FIELD_CHECK");

        store.putAgv(new AgvStatus("AGV-B01", 30.0, 38.8, 1.57, "D_S2", false, 64.0, "T-000123", List.of(),
                List.of(), 0, 0, false, 8, T0, T0.plusSeconds(10))); // 정상 state를 다시 받음
        service.onTrackingChange(change);

        assertThat(repository.rows()).singleElement().extracting(Alert::status).isEqualTo(AlertStatus.CLEARED);
        assertThat(repository.events()).extracting(InMemoryAlertRepository.Event::type)
                .containsExactly(AlertEventType.OPENED, AlertEventType.CLEARED);
    }

    @Test
    void 완료된_task의_order_id만_남은_AGV_끊김은_운반_중이_아니다() {
        lostAgvWithTask("COMPLETED");

        service.onTrackingChange(new TrackingChange(TrackingChange.Kind.AGV, "AGV-B01"));

        assertThat(((AlertResponse) published.getFirst()).causes()).extracting(AlertResponse.NoteResponse::code)
                .contains("AGV_NO_TRANSFER").doesNotContain("AGV_TRANSFER");
    }

    // ---- AGV 진행 없음 (T3-75) ----

    /** 11/18 B04 모양: 주문을 끝내고 D_Q1에 서 있는데 FMS 작업은 TO_PICKUP */
    private void stalledB04(boolean driving) {
        store.putTask(new FmsTask("T-000123", "BODY_TRANSFER", "TO_PICKUP", "PV5-261118-0007", "PLAN-261118-01", 7,
                "CARGO", 1, "ST-WAIT-B", "ST-BF-OUT", "AGV-B04", null, null, 1, T0, T0));
        store.putAgv(new AgvStatus("AGV-B04", 0.0, 0.0, 0.0, "D_Q1", driving, 80, "T-000123", List.of(), List.of(),
                0, 0, false, 1, T0, T0));
    }

    private List<Alert> stallRows() {
        return repository.rows().stream().filter(a -> a.type() == AlertType.AGV_STALLED).toList();
    }

    private long stallSent() {
        return published.stream().filter(m -> ((AlertResponse) m).type().equals("AGV_STALLED")).count();
    }

    @Test
    void 진행_없음이_판정_시간_이어지면_1초_판정에서_열어_저장하고_보내고_한_번만_보내고_다시_달리면_해제() {
        stalledB04(false);
        service.evaluate();
        clock.advance(Duration.ofSeconds(19));
        service.evaluate();
        assertThat(stallRows()).isEmpty();

        clock.advance(Duration.ofSeconds(1)); // 판정 시간 20초
        service.evaluate();
        clock.advance(Duration.ofSeconds(1));
        service.evaluate(); // 같은 상태 반복

        assertThat(stallRows()).singleElement().satisfies(a -> {
            assertThat(a.level()).isEqualTo(AlertLevel.WARNING);
            assertThat(a.target()).isEqualTo("AGV-B04");
        });
        assertThat(stallSent()).isEqualTo(1);
        AlertResponse sent = published.stream().map(m -> (AlertResponse) m)
                .filter(m -> m.type().equals("AGV_STALLED")).findFirst().orElseThrow();
        assertThat(sent.sinceAt()).isEqualTo("2026-11-16T18:00:00+09:00"); // 멈춤 시작 시각, KST

        stalledB04(true); // 주행 재개
        service.evaluate();

        assertThat(stallRows()).singleElement().extracting(Alert::status).isEqualTo(AlertStatus.CLEARED);
        assertThat(repository.events()).extracting(InMemoryAlertRepository.Event::type)
                .containsExactly(AlertEventType.OPENED, AlertEventType.CLEARED);
    }

    @Test
    void 기준정보_반영_뒤에도_열린_진행_없음을_이어서_보고_해제한다() {
        stalledB04(false);
        service.evaluate();
        clock.advance(Duration.ofSeconds(20));
        service.evaluate();

        service.reload(AlertFixtures.settings(), AlertFixtures.master());
        clock.advance(Duration.ofSeconds(1));
        service.evaluate();
        assertThat(stallSent()).isEqualTo(1); // 다시 열거나 바꾸지 않는다

        stalledB04(true);
        service.evaluate();
        assertThat(stallRows()).singleElement().extracting(Alert::status).isEqualTo(AlertStatus.CLEARED);
    }

    @Test
    void 기준정보에서_충전기가_감시_제외되면_열린_통신_끊김을_해제하고_반복_반영해도_중복_이력이_없다() {
        equipment(store, "CHA-EQ1", EquipState.COMM_LOST);
        service.onTrackingChange(new TrackingChange(TrackingChange.Kind.EQUIPMENT, "CHA-EQ1"));

        service.reload(AlertFixtures.settings(), AlertFixtures.master(Set.of("CHA-EQ1", "CHB-EQ1")));
        service.reload(AlertFixtures.settings(), AlertFixtures.master(Set.of("CHA-EQ1", "CHB-EQ1")));

        assertThat(repository.rows()).singleElement().extracting(Alert::status).isEqualTo(AlertStatus.CLEARED);
        assertThat(repository.events()).extracting(InMemoryAlertRepository.Event::type)
                .containsExactly(AlertEventType.OPENED, AlertEventType.CLEARED);
    }

    @Test
    void 감시_제외였던_설비가_다시_감시_대상이면_이미_COMM_LOST인_상태로_경보를_한_번_연다() {
        service.reload(AlertFixtures.settings(), AlertFixtures.master(Set.of("CHA-EQ1")));
        equipment(store, "CHA-EQ1", EquipState.COMM_LOST);
        service.onTrackingChange(new TrackingChange(TrackingChange.Kind.EQUIPMENT, "CHA-EQ1"));
        assertThat(repository.rows()).isEmpty();

        service.reload(AlertFixtures.settings(), AlertFixtures.master());
        service.reload(AlertFixtures.settings(), AlertFixtures.master());

        assertThat(repository.rows()).singleElement().satisfies(alert -> {
            assertThat(alert.type()).isEqualTo(AlertType.COMM_LOST);
            assertThat(alert.status()).isEqualTo(AlertStatus.OPEN);
            assertThat(alert.target()).isEqualTo("CHA-EQ1");
        });
        assertThat(repository.events()).extracting(InMemoryAlertRepository.Event::type)
                .containsExactly(AlertEventType.OPENED);
    }

    @Test
    void 기준정보에서_삭제된_설비의_남은_COMM_LOST_상태로_경보를_다시_열지_않는다() {
        service.reload(AlertFixtures.settings(), AlertFixtures.master(Set.of("CHA-EQ1")));
        equipment(store, "CHA-EQ1", EquipState.COMM_LOST);
        service.onTrackingChange(new TrackingChange(TrackingChange.Kind.EQUIPMENT, "CHA-EQ1"));

        service.reload(AlertFixtures.settings(), AlertFixtures.master(Set.of(), Set.of("S2-EQ1", "S2-EQ2")));

        assertThat(repository.rows()).isEmpty();
        assertThat(published).isEmpty();
    }

    @Test
    void 진행_없음이_열리는_그_판정에서_정지_권고도_그_AGV를_쉬는_AGV로_세지_않는다() {
        busyBodyAgvs("AGV-B01", "AGV-B02", "AGV-B03"); // 나머지는 작업 중(확정). 신호가 없으면 UNKNOWN (T3-87 4번)
        carWorking(store, "PV5-261116-0010", "CARGO", "M5", clock.instant(), 72);
        carInBf(store, "PV5-261116-0009", "CARGO", clock.instant(), 30);
        bf(store, LineCondition.RUN, 1);
        stalledB04(false);
        store.putAgv(new AgvStatus("AGV-B04", 0.0, 0.0, 0.0, "D_WB", false, 80, "T-000123", List.of(), List.of(),
                0, 0, false, 1, T0, T0)); // 대기 장소(BF까지 18초): 모양은 쉬는 AGV
        service.evaluate();
        assertThat(lineStopOpened()).isFalse(); // 쉬는 AGV로 세면 여유가 충분하다

        clock.advance(Duration.ofSeconds(20));
        service.evaluate(); // 진행 없음을 먼저 열고, 같은 판정에서 정지 권고가 그것을 본다

        Alert lineStop = repository.rows().stream().filter(a -> a.type() == AlertType.LINE_STOP_RISK)
                .findFirst().orElseThrow();
        assertThat(lineStop.level()).isEqualTo(AlertLevel.CRITICAL);
        assertThat(lineStop.causes().getFirst().message()).contains("진행 없음: AGV-B04(D_WB, 18:00:00부터)");
        assertThat(lineStop.actions()).extracting(a -> a.code()).containsExactly("CALL_FMS");
    }

    @Test
    void 재시작_대기_중에는_진행_없음을_세지_않는다() {
        stalledB04(false);
        service.restore(); // 차체 AGV state를 기다림(최대 통신 끊김 판정 5초)
        service.evaluate();

        clock.advance(Duration.ofSeconds(5)); // 대기 끝: 여기서부터 센다
        service.evaluate();
        clock.advance(Duration.ofSeconds(15)); // T0+20: 대기 중에도 셌다면 여기서 열린다
        service.evaluate();
        assertThat(stallRows()).isEmpty();

        clock.advance(Duration.ofSeconds(5)); // 센 지 20초
        service.evaluate();
        assertThat(stallRows()).hasSize(1);
    }

    // ---- 정지 권고 ----

    @Test
    void BF가_차고_쉬는_AGV가_없으면_1초_판정에서_CRITICAL_권고() {
        bfFullNoAgv();

        service.evaluate();

        Alert alert = repository.rows().getFirst();
        assertThat(alert.type()).isEqualTo(AlertType.LINE_STOP_RISK);
        assertThat(alert.level()).isEqualTo(AlertLevel.CRITICAL);
        assertThat(alert.marginS()).isNull(); // 무한대
        assertThat(((AlertResponse) published.getFirst()).causes()).isNotEmpty();
    }

    @Test
    void 재시작_복구_뒤에도_정지_권고의_가장_위험했던_순간이_이어진다() { // T3-100
        bfFullNoAgv();
        service.evaluate(); // 비움 불가(−∞)로 연다 → worst = 비움 불가, T0
        AlertService restarted = AlertService.create(repository, (channel, message) -> { }, store,
                AlertFixtures.settings(), AlertFixtures.master(), clock);
        restarted.restore();
        clock.advance(Duration.ofSeconds(30));
        idleAgv(store, "AGV-B01", "D_S1"); // 이제 94초에 온다 → 여유 숫자(음수)
        BODY_AGVS.forEach(id -> restarted.onTrackingChange(new TrackingChange(TrackingChange.Kind.AGV, id)));

        restarted.evaluate();

        Alert alert = repository.rows().getFirst();
        assertThat(alert.status()).isNotEqualTo(AlertStatus.CLEARED);
        assertThat(alert.marginS()).isNotNull(); // 지금은 숫자
        assertThat(alert.calc().worst().marginS()).isNull(); // 가장 위험했던 순간은 복구 전 비움 불가 그대로
        assertThat(alert.calc().worst().at()).isEqualTo(T0);
    }

    @Test
    void worst나_결정_원인만_바뀌면_이력은_늘지_않고_정지_권고_전송은_판정마다_많아야_1번() { // T3-100 조정 2
        carWorking(store, "PV5-261116-0010", "CARGO", "M5", clock.instant(), 72);
        carInBf(store, "PV5-261116-0009", "CARGO", clock.instant(), 60);
        idleAgv(store, "AGV-B01", "D_S1"); // 94초 → 여유 52 − 94 = −42, CRITICAL
        busyBodyAgvs("AGV-B02", "AGV-B03", "AGV-B04");
        bf(store, LineCondition.RUN, 2);
        int evaluations = 0;

        service.evaluate(); // 열림
        evaluations++;
        for (int s = 1; s <= 10; s++) {
            clock.advance(Duration.ofSeconds(1)); // t_next가 줄어 여유가 매초 낮아진다 → worst 갱신
            if (s == 5) {
                AlertFixtures.agv(store, "AGV-B02", "D_WB", "", List.of(), 80, true); // 더 가까운 AGV 끊김 → 원인 바뀜
            }
            service.evaluate();
            evaluations++;
        }

        Alert alert = repository.rows().getFirst();
        assertThat(alert.level()).isEqualTo(AlertLevel.CRITICAL);
        assertThat(alert.calc().primaryCause()).isEqualTo(com.sfaas3.team3.alert.domain.LineStopCause.AGV_COMM_LOST);
        assertThat(alert.calc().worst().marginS()).isEqualTo(-52); // 매초 낮아져 마지막 판정이 가장 낮다
        assertThat(alert.calc().worst().at()).isEqualTo(T0.plusSeconds(10));
        assertThat(repository.events()).extracting(InMemoryAlertRepository.Event::type)
                .containsExactly(AlertEventType.OPENED); // 열림·단계 변경·확인·해제만 이력
        long lineStopMessages = published.stream()
                .filter(m -> "LINE_STOP_RISK".equals(((AlertResponse) m).type())).count();
        assertThat(lineStopMessages).isLessThanOrEqualTo(evaluations);
    }

    // ---- 여유시간 이력 (T3-100 §3) ----

    /** offer로 받은 것: 시각, 계산 값(없으면 null), 열린 정지 권고 단계(없으면 null) */
    private record Offered(java.time.Instant at, com.sfaas3.team3.alert.domain.MarginCalc calc, AlertLevel level) {
    }

    private AlertService withRecorder(List<Offered> offered) {
        return AlertService.create(repository, (channel, message) -> { }, store, AlertFixtures.settings(),
                AlertFixtures.master(), clock, KitStockSource.NONE,
                (now, calc, level) -> offered.add(new Offered(now, calc, level)));
    }

    @Test
    void 판정마다_계산_값과_판정_뒤_열린_정지_권고_단계를_이력_저장에_넘긴다() {
        List<Offered> offered = new ArrayList<>();
        AlertService recording = withRecorder(offered);
        bfFullNoAgv();

        recording.evaluate();

        assertThat(offered).singleElement().satisfies(o -> {
            assertThat(o.at()).isEqualTo(T0);
            assertThat(o.calc().state()).isEqualTo(MarginState.CANNOT_CLEAR);
            assertThat(o.level()).isEqualTo(AlertLevel.CRITICAL); // 이번 판정에서 연 단계
        });
    }

    @Test
    void 정지_권고가_없으면_단계는_null_계산할_수_없으면_계산_값도_null() {
        List<Offered> offered = new ArrayList<>();
        AlertService recording = withRecorder(offered);
        carWorking(store, "PV5-261116-0010", "CARGO", "M5", clock.instant(), 72);
        idleAgv(store, "AGV-B01", "D_WB");
        bf(store, LineCondition.RUN, 0); // 여유 282초: 정상

        recording.evaluate();
        store.putLine(new com.sfaas3.team3.tracking.domain.LineState("BF", LineCondition.COMM_LOST, 0, 2, null, T0,
                T0)); // BF 상태 모름 → 계산하지 않음
        clock.advance(Duration.ofSeconds(1));
        recording.evaluate();

        assertThat(offered).hasSize(2);
        assertThat(offered.get(0).calc()).isNotNull();
        assertThat(offered.get(0).level()).isNull();
        assertThat(offered.get(1).calc()).isNull();
    }

    @Test
    void 재시작_대기_중에는_이력_저장에_넘기지_않는다() {
        List<Offered> offered = new ArrayList<>();
        AlertService recording = withRecorder(offered);
        restoredBfFullAgvsUnknown();
        recording.restore();

        recording.evaluate();

        assertThat(offered).isEmpty();
    }

    // ---- 재시작 직후 (decision D-065) ----

    private static final List<String> BODY_AGVS = List.of("AGV-B01", "AGV-B02", "AGV-B03", "AGV-B04");

    /** 복구 직후 모습: M5 차 + BF 가득, 차체 AGV 4대는 DB에서 복구돼 남은 노드 수를 모름 */
    private void restoredBfFullAgvsUnknown() {
        carWorking(store, "PV5-261116-0010", "CARGO", "M5", clock.instant(), 72);
        carInBf(store, "PV5-261116-0009", "CARGO", clock.instant(), 60);
        bf(store, LineCondition.RUN, 2);
        BODY_AGVS.forEach(id -> agvState(store, id, "D_WB", "T-000100", false, List.of(), null, null));
    }

    /** M8이 실시간 state를 받아 알림을 보낸 것처럼: 작업 중 상태로 바꾸고 알림 */
    private void receivedBusy(String agvId) {
        busyAgv(store, agvId, "D_S1");
        service.onTrackingChange(new TrackingChange(TrackingChange.Kind.AGV, agvId));
    }

    private boolean lineStopOpened() {
        return repository.rows().stream().anyMatch(a -> a.type() == AlertType.LINE_STOP_RISK);
    }

    @Test
    void 복구_직후_BF가_가득이고_AGV_남은_수를_모르면_정지_권고를_열지_않는다() {
        restoredBfFullAgvsUnknown();
        service.restore();

        service.evaluate();

        assertThat(lineStopOpened()).isFalse(); // 막지 않으면 "쉬는 AGV 없음" → CANNOT_CLEAR로 열린다
    }

    @Test
    void 차체_AGV마다_실시간_state를_한_번_받으면_바로_판정을_시작한다() {
        restoredBfFullAgvsUnknown();
        service.restore();
        BODY_AGVS.forEach(this::receivedBusy);
        clock.advance(Duration.ofSeconds(1)); // 통신 끊김 판정 시간(5초)보다 이르다

        service.evaluate();

        assertThat(lineStopOpened()).isTrue(); // 모두 작업 중이라 정말 쉬는 AGV가 없다
    }

    @Test
    void 한_AGV가_끝까지_안_오면_통신_끊김_판정_시간이_지난_뒤_판정을_시작한다() {
        restoredBfFullAgvsUnknown();
        service.restore();
        BODY_AGVS.subList(0, 3).forEach(this::receivedBusy); // AGV-B04는 안 옴

        clock.advance(Duration.ofSeconds(4));
        service.evaluate();
        assertThat(lineStopOpened()).as("4초: 아직 기다림").isFalse();

        clock.advance(Duration.ofSeconds(1));
        service.evaluate();
        assertThat(lineStopOpened()).as("5초(운영 기준 통신 끊김 판정 시간): 판정 시작").isTrue();
    }

    @Test
    void 통신_끊김_알림은_실시간_state를_받은_것으로_치지_않는다() {
        restoredBfFullAgvsUnknown();
        service.restore();
        BODY_AGVS.subList(0, 3).forEach(this::receivedBusy);
        AlertFixtures.agv(store, "AGV-B04", "D_WB", "", List.of(), 80, true); // M8이 끊김으로 바꾸고 알림
        service.onTrackingChange(new TrackingChange(TrackingChange.Kind.AGV, "AGV-B04"));

        service.evaluate();

        assertThat(lineStopOpened()).isFalse();
    }

    @Test
    void 기다리는_동안에도_기본_경보는_막지_않는다() {
        restoredBfFullAgvsUnknown();
        service.restore();
        equipment(store, "S2-EQ2", EquipState.FAULT);

        service.onTrackingChange(new TrackingChange(TrackingChange.Kind.EQUIPMENT, "S2-EQ2"));

        assertThat(repository.rows()).extracting(Alert::type).containsExactly(AlertType.EQUIP_FAULT);
    }

    @Test
    void 쉬는_AGV가_없어도_BF_픽업_담당_AGV가_오고_있으면_그_ETA로_여유를_계산한다() {
        bfFullNoAgv(); // AGV-B01은 작업 중 → 쉬는 AGV 없음
        store.putTask(new FmsTask("T-000200", "BODY_TRANSFER", "TO_PICKUP", "PV5-261116-0009", "PLAN-261116-01", 9,
                "CARGO", 1, "ST-BF-OUT", "ST-S2-N", null, null, "AGV-B01", 120, null, 2, clock.instant(),
                clock.instant(), 40)); // T3-87: BF 슬롯 해제까지 40초

        service.evaluate();

        AlertResponse opened = (AlertResponse) published.getLast();
        assertThat(opened.marginState()).isEqualTo("NUMBER"); // ∞(CANNOT_CLEAR)가 아니다
        assertThat(opened.marginS()).isEqualTo(12); // t_full 52(M5 남은 시간) − t_clear 40
        assertThat(opened.level()).isEqualTo("WARNING");
    }

    @Test
    void 비울_수_없는_권고는_margin_state가_CANNOT_CLEAR() {
        bfFullNoAgv();

        service.evaluate();

        AlertResponse opened = (AlertResponse) published.getLast();
        assertThat(opened.marginS()).isNull();
        assertThat(opened.marginState()).isEqualTo("CANNOT_CLEAR");
    }

    @Test
    void 열린_권고가_만차_위험_없음으로_바뀌면_margin_s는_그대로_null이어도_NO_RISK로_다시_보낸다() {
        bfFullNoAgv();
        service.evaluate(); // CRITICAL, CANNOT_CLEAR
        int before = published.size();

        carInBf(store, "PV5-261116-0010", "CARGO", clock.instant(), 0); // M5의 차가 BF로: 메인 라인이 빔
        clock.advance(Duration.ofSeconds(1));
        service.evaluate();

        assertThat(published).hasSize(before + 1); // 여유 초·단계·원인이 같아도 여유 상태가 바뀌면 보낸다
        AlertResponse after = (AlertResponse) published.getLast();
        assertThat(after.status()).isEqualTo("OPEN"); // 해제는 10초 뒤
        assertThat(after.marginS()).isNull();
        assertThat(after.marginState()).isEqualTo("NO_RISK");
        assertThat(repository.rows().getFirst().calc().state()).isEqualTo(MarginState.NO_RISK); // 저장도 됨
    }

    @Test
    void 같은_원인으로_다시_계산해도_권고는_1건만_남는다() {
        bfFullNoAgv();

        for (int i = 0; i < 5; i++) {
            service.evaluate();
            clock.advance(Duration.ofSeconds(1));
        }

        assertThat(repository.rows()).hasSize(1);
        assertThat(published).hasSize(1); // 단계·원인·여유가 그대로라 다시 보내지 않는다
    }

    @Test
    void 판정_시각은_Clock에서_받는다() {
        bfFullNoAgv();
        clock.advance(Duration.ofMinutes(3));

        service.evaluate();

        assertThat(repository.rows().getFirst().openedAt()).isEqualTo(T0.plus(Duration.ofMinutes(3)));
    }

    // ---- 확인 ----

    @Test
    void 확인하면_ACKED와_누가_언제를_저장하고_보낸다() {
        bfFullNoAgv();
        service.evaluate();
        long id = repository.rows().getFirst().id();
        clock.advance(Duration.ofSeconds(5));

        AlertResponse acked = service.acknowledge(id, "12345678");

        assertThat(acked.status()).isEqualTo("ACKED");
        assertThat(acked.ackedBy()).isEqualTo("12345678");
        assertThat(repository.findById(id).orElseThrow().ackedAt()).isEqualTo(T0.plusSeconds(5));
        assertThat(repository.events()).extracting(InMemoryAlertRepository.Event::actor).contains("12345678");
        assertThat(published).hasSize(2);
    }

    @Test
    void 같은_확인을_두_번_보내면_CONFLICT() {
        bfFullNoAgv();
        service.evaluate();
        long id = repository.rows().getFirst().id();
        service.acknowledge(id, "12345678");

        assertThatThrownBy(() -> service.acknowledge(id, "12345678"))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).errorCode()).isEqualTo(ErrorCode.CONFLICT);
    }

    @Test
    void 해제된_경보를_확인하면_CONFLICT() {
        equipment(store, "S2-EQ2", EquipState.FAULT);
        service.onTrackingChange(new TrackingChange(TrackingChange.Kind.EQUIPMENT, "S2-EQ2"));
        long id = repository.rows().getFirst().id();
        equipment(store, "S2-EQ2", EquipState.IDLE);
        service.onTrackingChange(new TrackingChange(TrackingChange.Kind.EQUIPMENT, "S2-EQ2"));

        assertThatThrownBy(() -> service.acknowledge(id, "12345678"))
                .extracting(e -> ((BusinessException) e).errorCode()).isEqualTo(ErrorCode.CONFLICT);
    }

    @Test
    void 없는_id를_확인하면_NOT_FOUND() {
        assertThatThrownBy(() -> service.acknowledge(999, "12345678"))
                .extracting(e -> ((BusinessException) e).errorCode()).isEqualTo(ErrorCode.NOT_FOUND);
        assertThatThrownBy(() -> service.get(999))
                .extracting(e -> ((BusinessException) e).errorCode()).isEqualTo(ErrorCode.NOT_FOUND);
    }

    // ---- 목록 ----

    @Test
    void 목록은_열린_것과_해제된_것을_상태로_거른다() {
        bfFullNoAgv();
        service.evaluate();
        equipment(store, "S2-EQ2", EquipState.FAULT);
        service.onTrackingChange(new TrackingChange(TrackingChange.Kind.EQUIPMENT, "S2-EQ2"));
        equipment(store, "S2-EQ2", EquipState.IDLE);
        service.onTrackingChange(new TrackingChange(TrackingChange.Kind.EQUIPMENT, "S2-EQ2"));

        assertThat(service.list(null)).hasSize(2);
        assertThat(service.list("CLEARED")).extracting(AlertResponse::type).containsExactly("EQUIP_FAULT");
        assertThat(service.list("OPEN")).extracting(AlertResponse::type).containsExactly("LINE_STOP_RISK");
        assertThatThrownBy(() -> service.list("WRONG"))
                .extracting(e -> ((BusinessException) e).errorCode()).isEqualTo(ErrorCode.VALIDATION_ERROR);
    }

    // ---- 재시작 복구 ----

    @Test
    void 재시작하면_열린_경보를_DB에서_복구하고_보내지_않는다_다시_계산해도_새로_만들지_않는다() {
        bfFullNoAgv();
        service.evaluate();
        long id = repository.rows().getFirst().id();
        published.clear();

        AlertService restarted = AlertService.create(repository, (c, m) -> published.add(m), store,
                AlertFixtures.settings(), AlertFixtures.master(), clock);
        restarted.restore();
        clock.advance(Duration.ofSeconds(5)); // AGV state를 기다리는 시간(통신 끊김 판정 5초)이 지나 실제로 다시 계산한다 (D-065)
        restarted.evaluate();

        assertThat(published).isEmpty();
        assertThat(repository.rows()).singleElement().extracting(Alert::id).isEqualTo(id);
    }

    @Test
    void 재시작하면_저장된_충전기_통신_끊김을_해제하고_두_번_복구해도_해제_이력은_한_번() {
        equipment(store, "CHA-EQ1", EquipState.COMM_LOST);
        service.onTrackingChange(new TrackingChange(TrackingChange.Kind.EQUIPMENT, "CHA-EQ1"));
        published.clear();

        AlertService restarted = AlertService.create(repository, (channel, message) -> published.add(message), store,
                AlertFixtures.settings(), AlertFixtures.master(Set.of("CHA-EQ1", "CHB-EQ1")), clock);
        restarted.restore();
        restarted.restore();

        assertThat(repository.rows()).singleElement().extracting(Alert::status).isEqualTo(AlertStatus.CLEARED);
        assertThat(repository.events()).extracting(InMemoryAlertRepository.Event::type)
                .containsExactly(AlertEventType.OPENED, AlertEventType.CLEARED);
        assertThat(published).singleElement().isInstanceOf(AlertResponse.class);
    }

    @Test
    void 확인한_권고가_다시_올라가면_REOPENED_이력() {
        busyBodyAgvs("AGV-B02", "AGV-B03", "AGV-B04"); // 나머지는 작업 중(확정). 신호가 없으면 UNKNOWN (T3-87 4번)
        carWorking(store, "PV5-261116-0010", "CARGO", "M5", clock.instant(), 72);
        AlertFixtures.idleAgv(store, "AGV-B01", "D_WB"); // 18초
        bf(store, LineCondition.RUN, 2); // 여유 52 − 18 = 34 → WARNING
        service.evaluate();
        long id = repository.rows().getFirst().id();
        service.acknowledge(id, "12345678");

        busyAgv(store, "AGV-B01", "D_WB"); // AGV가 없어짐 → CRITICAL
        service.evaluate();

        assertThat(repository.findById(id).orElseThrow().status()).isEqualTo(AlertStatus.OPEN);
        assertThat(repository.events()).extracting(InMemoryAlertRepository.Event::type)
                .containsExactly(AlertEventType.OPENED, AlertEventType.ACKED, AlertEventType.REOPENED);
    }

    // ---- 판단 불가 UNKNOWN (T3-87 4번) ----

    @Test
    void 차체_AGV_신호가_하나_없으면_판단_불가로_WARNING을_열고_margin_state는_UNKNOWN() {
        carWorking(store, "PV5-261116-0010", "CARGO", "M5", clock.instant(), 72);
        carInBf(store, "PV5-261116-0009", "CARGO", clock.instant(), 60);
        busyBodyAgvs("AGV-B01", "AGV-B02", "AGV-B03");
        AlertFixtures.agv(store, "AGV-B04", "D_WB", "", List.of(), 80, true); // 통신 끊김: 후보 아님, 확정도 아님
        bf(store, LineCondition.RUN, 2);

        service.evaluate();

        AlertResponse opened = (AlertResponse) published.getLast();
        assertThat(opened.level()).isEqualTo("WARNING"); // 근거 없이 정지를 권하지 않는다
        assertThat(opened.marginState()).isEqualTo("UNKNOWN");
        assertThat(opened.marginS()).isNull();
        assertThat(repository.rows().getFirst().calc().state()).isEqualTo(MarginState.UNKNOWN); // 저장도 됨
    }

    @Test
    void CRITICAL이던_권고는_AGV_신호가_끊겨_판단_불가가_돼도_CRITICAL을_유지하고_확인해도_그대로다() {
        bfFullNoAgv(); // 4대 모두 작업 중 → CRITICAL, CANNOT_CLEAR
        service.evaluate();
        long id = repository.rows().getFirst().id();

        AlertFixtures.agv(store, "AGV-B04", "D_WB", "", List.of(), 80, true); // 한 대 통신 끊김
        clock.advance(Duration.ofSeconds(1));
        service.evaluate();
        service.acknowledge(id, "12345678"); // 확인은 인지 기록일 뿐
        clock.advance(Duration.ofSeconds(30));
        service.evaluate();

        Alert held = repository.findById(id).orElseThrow();
        assertThat(held.level()).isEqualTo(AlertLevel.CRITICAL);
        assertThat(held.calc().state()).isEqualTo(MarginState.UNKNOWN);
        assertThat(held.clearedAt()).isNull(); // 판단 불가 동안 해제하지 않는다
    }
}
