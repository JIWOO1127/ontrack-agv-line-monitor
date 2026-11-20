package com.sfaas3.team3.tracking.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.sfaas3.team3.tracking.domain.FmsTask;
import com.sfaas3.team3.tracking.domain.TaskAssignment;
import com.sfaas3.team3.tracking.dto.RejectReason;
import com.sfaas3.team3.tracking.repository.TaskSnapshot;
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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** FMS task·배정 (계약 3.7·3.8, T3-26). 메모리만, 알림은 리스너로 받아 적는다. */
class TaskTrackingTest {

    private static final String TASK = "PLAN-261116-01-1-1-L1";
    private static final Instant T0 = Instant.parse("2026-11-16T01:00:00Z");

    private final MutableClock clock = new MutableClock(T0);
    private final Messages msg = new Messages(clock);
    private final List<TrackingChange> changes = new ArrayList<>();
    private TrackingService service = new TrackingService(TestMasterData.basic(), clock, TrackingRepository.NONE,
            List.of(changes::add));

    // ---- 정상 ----

    @Test
    void task를_받으면_현재_task로_두고_TASK_알림을_한_번_보낸다() {
        assertThat(send(msg.fmsTask(TASK, "TO_PICKUP", 3))).isEqualTo(Status.ACCEPTED);

        FmsTask task = service.task(TASK).orElseThrow();
        assertThat(task.type()).isEqualTo("BODY_TRANSFER");
        assertThat(task.status()).isEqualTo("TO_PICKUP");
        assertThat(task.bodyNo()).isEqualTo("PV5-261116-0003");
        assertThat(task.planId()).isEqualTo("PLAN-261116-01");
        assertThat(task.planSeq()).isEqualTo(3);
        assertThat(task.spec()).isEqualTo("CARGO");
        assertThat(task.leg()).isEqualTo(1);
        assertThat(task.fromStation()).isEqualTo("ST-BF-OUT");
        assertThat(task.toStation()).isEqualTo("ST-S2-N");
        assertThat(task.agvId()).isEqualTo("AGV-B01");
        assertThat(task.etaS()).isEqualTo(48);
        assertThat(task.blockCause()).isNull();
        assertThat(task.revision()).isEqualTo(3);
        assertThat(task.ts()).isEqualTo(T0);
        assertThat(changes).containsExactly(new TrackingChange(TrackingChange.Kind.TASK, TASK));
    }

    @Test
    void PLANNED_없이_ASSIGNED로_처음_와도_새_task로_만든다() {
        assertThat(send(msg.fmsTask(TASK, "ASSIGNED", 2))).isEqualTo(Status.ACCEPTED);

        assertThat(service.task(TASK).orElseThrow().status()).isEqualTo("ASSIGNED");
        assertThat(service.tasks()).hasSize(1);
    }

    @Test
    void 새_revision이_오면_상태를_바꾸고_다시_알린다() {
        send(msg.fmsTask(TASK, "ASSIGNED", 2));
        send(msg.fmsTask(TASK, "TO_PICKUP", 3).with("eta_s", 30));

        FmsTask task = service.task(TASK).orElseThrow();
        assertThat(task.status()).isEqualTo("TO_PICKUP");
        assertThat(task.etaS()).isEqualTo(30);
        assertThat(changes).hasSize(2);
    }

    @Test
    void KIT_SUPPLY는_키트와_수량을_현재_task에_저장한다() {
        Msg supply = msg.fmsTask(TASK, "ASSIGNED", 2)
                .with("type", "KIT_SUPPLY")
                .with("kit_code", "KIT-S2")
                .with("qty", 6);

        assertThat(send(supply)).isEqualTo(Status.ACCEPTED);

        FmsTask task = service.task(TASK).orElseThrow();
        assertThat(task.kitCode()).isEqualTo("KIT-S2");
        assertThat(task.qty()).isEqualTo(6);
    }

    @Test
    void BODY_TRANSFER에_키트와_수량이_오면_검사하고_그대로_저장한다() {
        Msg transfer = msg.fmsTask(TASK, "ASSIGNED", 2)
                .with("kit_code", "KIT-S1")
                .with("qty", 2);

        assertThat(send(transfer)).isEqualTo(Status.ACCEPTED);
        assertThat(service.task(TASK).orElseThrow())
                .extracting(FmsTask::kitCode, FmsTask::qty)
                .containsExactly("KIT-S1", 2);
    }

    @Test
    void BODY_TRANSFER에_모르는_키트나_0이하_수량이_오면_거부한다() {
        Msg transfer = msg.fmsTask(TASK, "ASSIGNED", 2)
                .with("kit_code", "KIT-S1")
                .with("qty", 2);

        assertThat(send(transfer.with("kit_code", "KIT-X"))).isEqualTo(Status.REJECTED);
        assertThat(send(transfer.with("qty", 0))).isEqualTo(Status.REJECTED);
        assertThat(send(transfer.with("qty", -1))).isEqualTo(Status.REJECTED);
        assertThat(service.rejectedCount(RejectReason.UNKNOWN_ID)).isEqualTo(1);
        assertThat(service.rejectedCount(RejectReason.INVALID_VALUE)).isEqualTo(2);
        assertThat(service.tasks()).isEmpty();
    }

    // ---- 같은 요청 두 번, 순서 ----

    @Test
    void 같은_msg_id가_두_번_오면_두_번째는_무시한다() {
        Msg m = msg.fmsTask(TASK, "ASSIGNED", 2);

        assertThat(send(m)).isEqualTo(Status.ACCEPTED);
        assertThat(send(m)).isEqualTo(Status.DUPLICATE);
        assertThat(changes).hasSize(1);
    }

    @Test
    void revision이_더_작은_옛_상태가_늦게_와도_되돌리지_않는다() {
        send(msg.fmsTask(TASK, "TO_DROPOFF", 5));

        assertThat(send(msg.fmsTask(TASK, "TO_PICKUP", 3))).isEqualTo(Status.STALE);

        FmsTask task = service.task(TASK).orElseThrow();
        assertThat(task.status()).isEqualTo("TO_DROPOFF");
        assertThat(task.revision()).isEqualTo(5);
        assertThat(changes).hasSize(1); // 옛 상태는 알리지 않는다
    }

    @Test
    void revision이_같으면_msg_id가_달라도_반영하지_않는다() {
        send(msg.fmsTask(TASK, "LOADING", 4));

        assertThat(send(msg.fmsTask(TASK, "BLOCKED", 4))).isEqualTo(Status.STALE);
        assertThat(service.task(TASK).orElseThrow().status()).isEqualTo("LOADING");
    }

    @Test
    void assignment가_task보다_먼저_와도_잃지_않고_task가_오면_붙는다() {
        assertThat(send(msg.fmsAssignment(TASK, "AGV-B01"))).isEqualTo(Status.ACCEPTED);
        assertThat(service.task(TASK)).isEmpty();
        assertThat(changes).isEmpty(); // task가 없으면 화면에 보낼 것이 없다

        send(msg.fmsTask(TASK, "ASSIGNED", 2));

        TaskAssignment a = service.taskAssignment(TASK).orElseThrow();
        assertThat(a.agvId()).isEqualTo("AGV-B01");
        assertThat(a.prevAgvId()).isNull();
        assertThat(a.reason()).isEqualTo("NEAREST");
        assertThat(a.detail()).isEqualTo("가장 가까운 쉬는 AGV (21.5 m)");
        assertThat(changes).containsExactly(new TrackingChange(TrackingChange.Kind.TASK, TASK));
    }

    @Test
    void task가_있을_때_assignment가_오면_다시_알린다() {
        send(msg.fmsTask(TASK, "ASSIGNED", 2));
        send(msg.fmsAssignment(TASK, "AGV-B02").with("prev_agv_id", "AGV-B01").with("reason", "MANUAL"));

        TaskAssignment a = service.taskAssignment(TASK).orElseThrow();
        assertThat(a.agvId()).isEqualTo("AGV-B02");
        assertThat(a.prevAgvId()).isEqualTo("AGV-B01");
        assertThat(a.reason()).isEqualTo("MANUAL");
        assertThat(changes).hasSize(2);
    }

    @Test
    void 진행_없음_재배정_reason을_받는다() { // T3-77: FMS 가 빈 채로 멈춘 AGV 의 task 를 넘길 때
        send(msg.fmsTask(TASK, "ASSIGNED", 2));
        assertThat(send(msg.fmsAssignment(TASK, "AGV-B02").with("prev_agv_id", "AGV-B01")
                .with("reason", "REASSIGN_AGV_STALLED"))).isNotEqualTo(Status.REJECTED);

        TaskAssignment a = service.taskAssignment(TASK).orElseThrow();
        assertThat(a.reason()).isEqualTo("REASSIGN_AGV_STALLED");
        assertThat(a.prevAgvId()).isEqualTo("AGV-B01");
    }

    @Test
    void 더_옛_시각의_assignment가_늦게_와도_마지막_배정을_바꾸지_않는다() {
        send(msg.fmsTask(TASK, "ASSIGNED", 2));
        Msg older = msg.fmsAssignment(TASK, "AGV-B01");
        clock.advance(Duration.ofSeconds(3));
        send(msg.fmsAssignment(TASK, "AGV-B02"));

        assertThat(send(older)).isEqualTo(Status.STALE);
        assertThat(service.taskAssignment(TASK).orElseThrow().agvId()).isEqualTo("AGV-B02");
    }

    @Test
    void int_범위를_넘는_revision도_받는다() {
        // FMS가 재시작해도 revision이 줄지 않게 시작 시각(밀리초)에서 시작한다(#60). 13자리라 int(2.1e9)를 넘는다.
        assertThat(send(msg.fmsTask(TASK, "ASSIGNED", 1).withJson("revision", "1790000000002")))
                .isEqualTo(Status.ACCEPTED);
        assertThat(service.task(TASK).orElseThrow().revision()).isEqualTo(1_790_000_000_002L);

        assertThat(send(msg.fmsTask(TASK, "TO_PICKUP", 1).withJson("revision", "1790000000003")))
                .isEqualTo(Status.ACCEPTED);
        assertThat(service.task(TASK).orElseThrow().status()).isEqualTo("TO_PICKUP");
    }

    @Test
    void int_범위를_넘는_revision도_작거나_같으면_반영하지_않는다() {
        send(msg.fmsTask(TASK, "TO_PICKUP", 1).withJson("revision", "1790000000003"));

        assertThat(send(msg.fmsTask(TASK, "ASSIGNED", 1).withJson("revision", "1790000000002")))
                .isEqualTo(Status.STALE);
        assertThat(send(msg.fmsTask(TASK, "ASSIGNED", 1).withJson("revision", "1790000000003")))
                .isEqualTo(Status.STALE);
        assertThat(service.task(TASK).orElseThrow().status()).isEqualTo("TO_PICKUP");
    }

    // ---- 값이 비었거나 범위 밖 ----

    @Test
    void 모르는_status는_거부한다() {
        assertThat(send(msg.fmsTask(TASK, "DRIVING", 2))).isEqualTo(Status.REJECTED);
        assertThat(service.rejectedCount(RejectReason.INVALID_VALUE)).isEqualTo(1);
        assertThat(service.task(TASK)).isEmpty();
        assertThat(changes).isEmpty();
    }

    @Test
    void 계약과_기준정보_시트의_예정_상태는_둘_다_받는다() {
        assertThat(send(msg.fmsTask(TASK, "PLANNED", 1))).isEqualTo(Status.ACCEPTED);
        assertThat(send(msg.fmsTask("PLAN-261116-01-1-1-L2", "REQUESTED", 1))).isEqualTo(Status.ACCEPTED);
    }

    @ParameterizedTest
    @ValueSource(strings = {"msg_id", "ts", "task_id", "type", "status", "revision"})
    void task_필수_필드가_빠지면_거부한다(String field) {
        assertThat(send(msg.fmsTask(TASK, "ASSIGNED", 2).without(field))).isEqualTo(Status.REJECTED);
        assertThat(service.rejectedCount(RejectReason.MISSING_FIELD)).isEqualTo(1);
        assertThat(service.tasks()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"msg_id", "ts", "task_id", "agv_id", "reason"})
    void assignment_필수_필드가_빠지면_거부한다(String field) {
        assertThat(send(msg.fmsAssignment(TASK, "AGV-B01").without(field))).isEqualTo(Status.REJECTED);
        assertThat(service.rejectedCount(RejectReason.MISSING_FIELD)).isEqualTo(1);
    }

    @Test
    void 모르는_type_reason은_거부하고_모르는_AGV는_UNKNOWN_ID() {
        assertThat(send(msg.fmsTask(TASK, "ASSIGNED", 2).with("type", "PAINT"))).isEqualTo(Status.REJECTED);
        assertThat(send(msg.fmsAssignment(TASK, "AGV-B01").with("reason", "RANDOM"))).isEqualTo(Status.REJECTED);
        assertThat(service.rejectedCount(RejectReason.INVALID_VALUE)).isEqualTo(2);

        assertThat(send(msg.fmsTask(TASK, "ASSIGNED", 2).with("agv_id", "AGV-X99"))).isEqualTo(Status.REJECTED);
        assertThat(send(msg.fmsAssignment(TASK, "AGV-X99"))).isEqualTo(Status.REJECTED);
        assertThat(service.rejectedCount(RejectReason.UNKNOWN_ID)).isEqualTo(2);
    }

    @Test
    void 배정_전_task는_agv_id가_null이어도_받는다() {
        assertThat(send(msg.fmsTask(TASK, "PLANNED", 1).with("agv_id", null).with("eta_s", null)))
                .isEqualTo(Status.ACCEPTED);
        assertThat(service.task(TASK).orElseThrow().agvId()).isNull();
    }

    // ---- BF 슬롯 해제 ETA pickup_eta_s (T3-87, 11/20 예림님 합의) ----

    @Test
    void pickup_eta_s가_오면_현재_task에_저장한다() {
        assertThat(send(msg.fmsTask(TASK, "TO_PICKUP", 3).with("pickup_eta_s", 12))).isEqualTo(Status.ACCEPTED);
        assertThat(service.task(TASK).orElseThrow().pickupEtaS()).isEqualTo(12);
    }

    @Test
    void pickup_eta_s가_없는_예전_메시지와_null은_모름으로_받는다() {
        assertThat(send(msg.fmsTask(TASK, "TO_PICKUP", 3))).isEqualTo(Status.ACCEPTED);
        assertThat(service.task(TASK).orElseThrow().pickupEtaS()).isNull();

        assertThat(send(msg.fmsTask(TASK, "LOADING", 4).with("pickup_eta_s", null))).isEqualTo(Status.ACCEPTED);
        assertThat(service.task(TASK).orElseThrow().pickupEtaS()).isNull();
    }

    @Test
    void 새_revision에서_pickup_eta_s가_null로_오면_이전_값을_남기지_않는다() {
        send(msg.fmsTask(TASK, "LOADING", 3).with("pickup_eta_s", 5));
        send(msg.fmsTask(TASK, "TO_DROPOFF", 4).with("pickup_eta_s", null));
        assertThat(service.task(TASK).orElseThrow().pickupEtaS()).isNull();
    }

    @Test
    void 같은_revision으로_pickup_eta_s가_달라져_와도_반영하지_않는다() {
        send(msg.fmsTask(TASK, "TO_PICKUP", 3).with("pickup_eta_s", 30));
        send(msg.fmsTask(TASK, "TO_PICKUP", 3).with("pickup_eta_s", 10));
        assertThat(service.task(TASK).orElseThrow().pickupEtaS()).isEqualTo(30);
    }

    @Test
    void pickup_eta_s가_음수면_거부하고_0은_받는다() {
        assertThat(send(msg.fmsTask(TASK, "LOADING", 2).with("pickup_eta_s", -1))).isEqualTo(Status.REJECTED);
        assertThat(service.rejectedCount(RejectReason.INVALID_VALUE)).isEqualTo(1);
        assertThat(send(msg.fmsTask(TASK, "LOADING", 3).with("pickup_eta_s", 0))).isEqualTo(Status.ACCEPTED);
    }

    @Test
    void revision이_1보다_작거나_eta_s가_음수면_거부한다() {
        assertThat(send(msg.fmsTask(TASK, "ASSIGNED", 0))).isEqualTo(Status.REJECTED);
        assertThat(send(msg.fmsTask(TASK, "ASSIGNED", 2).with("eta_s", -1))).isEqualTo(Status.REJECTED);
        assertThat(service.rejectedCount(RejectReason.INVALID_VALUE)).isEqualTo(2);
    }

    @ParameterizedTest
    @ValueSource(strings = {"kit_code", "qty"})
    void KIT_SUPPLY의_키트나_수량이_빠지면_거부한다(String field) {
        Msg supply = msg.fmsTask(TASK, "ASSIGNED", 2)
                .with("type", "KIT_SUPPLY")
                .with("kit_code", "KIT-S2")
                .with("qty", 6)
                .without(field);

        assertThat(send(supply)).isEqualTo(Status.REJECTED);
        assertThat(service.rejectedCount(RejectReason.MISSING_FIELD)).isEqualTo(1);
    }

    @Test
    void KIT_SUPPLY의_모르는_키트와_0이하_수량은_거부한다() {
        Msg supply = msg.fmsTask(TASK, "ASSIGNED", 2)
                .with("type", "KIT_SUPPLY")
                .with("kit_code", "KIT-S2")
                .with("qty", 6);

        assertThat(send(supply.with("kit_code", "KIT-X"))).isEqualTo(Status.REJECTED);
        assertThat(send(supply.with("qty", 0))).isEqualTo(Status.REJECTED);
        assertThat(send(supply.with("qty", -1))).isEqualTo(Status.REJECTED);
        assertThat(service.rejectedCount(RejectReason.UNKNOWN_ID)).isEqualTo(1);
        assertThat(service.rejectedCount(RejectReason.INVALID_VALUE)).isEqualTo(2);
    }

    @Test
    void ts가_5초_넘게_미래면_거부한다() {
        Msg future = msg.fmsTask(TASK, "ASSIGNED", 2).with("ts", Messages.kst(T0, Duration.ofSeconds(6)));
        Msg edge = msg.fmsTask(TASK, "ASSIGNED", 3).with("ts", Messages.kst(T0, Duration.ofSeconds(5)));

        assertThat(send(future)).isEqualTo(Status.REJECTED);
        assertThat(service.rejectedCount(RejectReason.FUTURE_TS)).isEqualTo(1);
        assertThat(send(edge)).isEqualTo(Status.ACCEPTED); // 정확히 5초는 받는다
    }

    // ---- 끝난 task 보관 ----

    @Test
    void 끝난_task는_30분_동안_남고_그_뒤_메모리에서_빠진다() {
        send(msg.fmsTask(TASK, "COMPLETED", 7));
        send(msg.fmsTask("PLAN-261116-01-1-1-L2", "TO_PICKUP", 2));

        clock.advance(Duration.ofMinutes(30).minusSeconds(1));
        service.evictFinishedTasks();
        assertThat(service.task(TASK)).isPresent();

        clock.advance(Duration.ofSeconds(1));
        service.evictFinishedTasks();
        assertThat(service.task(TASK)).isEmpty();
        assertThat(service.taskAssignment(TASK)).isEmpty();
        assertThat(service.task("PLAN-261116-01-1-1-L2")).isPresent(); // 진행 중인 task는 빼지 않는다
        assertThat(changes).hasSize(2); // 뺄 때는 알리지 않는다
    }

    @Test
    void task가_끝내_오지_않은_배정도_30분_뒤_빠진다() {
        send(msg.fmsAssignment(TASK, "AGV-B01"));

        clock.advance(Duration.ofMinutes(30));
        service.evictFinishedTasks();

        assertThat(service.taskAssignment(TASK)).isEmpty();
    }

    // ---- 재시작 복구 ----

    @Test
    void 복구한_task는_알리지_않고_옛_revision은_다시_반영하지_않는다() {
        FmsTask saved = new FmsTask(TASK, "BODY_TRANSFER", "TO_DROPOFF", "PV5-261116-0003", "PLAN-261116-01", 3,
                "CARGO", 1, "ST-BF-OUT", "ST-S2-N", "AGV-B01", 20, null, 5, T0, T0);
        TaskAssignment assigned = new TaskAssignment("m-1", TASK, "AGV-B01", null, "NEAREST", null, T0, T0);
        TrackingRepository repository = new TrackingRepository() {
            @Override
            public void saveVehicle(com.sfaas3.team3.tracking.domain.Vehicle v,
                                    com.sfaas3.team3.tracking.domain.WorkOrderEvent e) {
            }

            @Override
            public void saveEquipment(com.sfaas3.team3.tracking.domain.EquipmentState s,
                                      com.sfaas3.team3.tracking.domain.EquipmentEvent e) {
            }

            @Override
            public void saveLine(com.sfaas3.team3.tracking.domain.LineState s) {
            }

            @Override
            public void saveAgv(com.sfaas3.team3.tracking.domain.AgvStatus s) {
            }

            @Override
            public TrackingSnapshot loadAll() {
                return TrackingSnapshot.empty();
            }

            @Override
            public TaskSnapshot loadTasks(Instant finishedAfter) {
                return new TaskSnapshot(List.of(saved), List.of(assigned));
            }
        };
        service = new TrackingService(TestMasterData.basic(), clock, repository, List.of(changes::add));

        service.restore();

        assertThat(service.task(TASK)).hasValue(saved);
        assertThat(service.taskAssignment(TASK)).hasValue(assigned);
        assertThat(changes).isEmpty(); // 복구 중에는 보내지 않는다 (D-044)
        assertThat(send(msg.fmsTask(TASK, "TO_PICKUP", 4))).isEqualTo(Status.STALE);
        assertThat(send(msg.fmsTask(TASK, "UNLOADING", 6))).isEqualTo(Status.ACCEPTED);
        assertThat(changes).hasSize(1);
    }

    private Status send(Msg m) {
        return service.handle(m.topic(), m.json()).status();
    }
}
