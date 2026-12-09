package com.sfaas3.team3.tracking.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import com.sfaas3.team3.tracking.domain.AgvStatus;
import com.sfaas3.team3.tracking.domain.EquipState;
import com.sfaas3.team3.tracking.domain.EquipmentEvent;
import com.sfaas3.team3.tracking.domain.EquipmentState;
import com.sfaas3.team3.tracking.domain.LineCondition;
import com.sfaas3.team3.tracking.domain.LineState;
import com.sfaas3.team3.tracking.domain.Vehicle;
import com.sfaas3.team3.tracking.domain.WorkOrderEvent;
import com.sfaas3.team3.tracking.repository.TrackingRepository;
import com.sfaas3.team3.tracking.repository.TrackingSnapshot;
import com.sfaas3.team3.tracking.service.HandleResult.Status;
import com.sfaas3.team3.tracking.service.StateBatch.Marked;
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
 * #22 (계획 PR2 2-b): batch 모드에서 상태 메시지·끊김 판정은 DB 대신 바뀜만 표시하고, 저장 스레드가 꺼내 간다(D31).
 * batch 서비스의 저장소는 "DB 멈춤" 가짜다: 저장을 부르면 예외가 난다. 그래서 아래 batch 테스트가 모두 통과하면
 * handleState·markCommLost·꺼내기가 DB를 부르지 않는다는 뜻이다.
 */
class TrackingServiceBatchTest {

    private static final String EQUIP = "S2-EQ1";
    private static final String ZONE = "BF";
    private static final String AGV = "AGV-B01";

    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-09T01:00:00Z"));
    private final Messages msg = new Messages(clock);
    private final TrackingService service = new TrackingService(TestMasterData.basic(), clock,
            new StoppedDb(), List.of(), StateWriteMode.BATCH, new StateChangeBuffer());

    /** DB가 멈춘 것처럼: 상태 저장을 부르면 예외 */
    static final class StoppedDb implements TrackingRepository {
        @Override
        public void saveVehicle(Vehicle vehicle, WorkOrderEvent event) {
            throw stopped();
        }

        @Override
        public void saveEquipment(EquipmentState state, EquipmentEvent event) {
            throw stopped();
        }

        @Override
        public void saveLine(LineState state) {
            throw stopped();
        }

        @Override
        public void saveAgv(AgvStatus status) {
            throw stopped();
        }

        @Override
        public TrackingSnapshot loadAll() {
            return TrackingSnapshot.empty();
        }

        private static IllegalStateException stopped() {
            return new IllegalStateException("DB 멈춤: batch 모드 상태 처리는 DB를 부르면 안 된다");
        }
    }

    /** 부른 저장만 적어 둔다 (immediate 확인용) */
    static final class RecordingRepository implements TrackingRepository {
        final List<String> calls = new ArrayList<>();

        @Override
        public void saveVehicle(Vehicle vehicle, WorkOrderEvent event) {
            calls.add("vehicle");
        }

        @Override
        public void saveEquipment(EquipmentState state, EquipmentEvent event) {
            calls.add("equipment " + state.equipId());
        }

        @Override
        public void saveLine(LineState state) {
            calls.add("line " + state.zoneId());
        }

        @Override
        public void saveAgv(AgvStatus status) {
            calls.add("agv " + status.agvId());
        }

        @Override
        public TrackingSnapshot loadAll() {
            return TrackingSnapshot.empty();
        }
    }

    @Test
    void 상태_3종을_받으면_꺼낼_때_3행이_나온다() {
        Instant at = clock.instant();
        assertThat(handleState(msg.equipStatus(EQUIP, "RUN"))).isEqualTo(Status.ACCEPTED);
        assertThat(handleState(msg.lineStatus(ZONE, "RUN", 1, 2))).isEqualTo(Status.ACCEPTED);
        assertThat(handleState(msg.agvState(AGV, 1))).isEqualTo(Status.ACCEPTED);

        StateBatch batch = service.drainStateChanges();

        assertThat(batch.equipments()).extracting(m -> m.value().equipId(), Marked::markedAt)
                .containsExactly(tuple(EQUIP, at));
        assertThat(batch.lines()).extracting(m -> m.value().zoneId(), Marked::markedAt)
                .containsExactly(tuple(ZONE, at));
        assertThat(batch.agvs()).extracting(m -> m.value().agvId(), Marked::markedAt)
                .containsExactly(tuple(AGV, at));
        assertThat(batch.events()).extracting(EquipmentEvent::from, EquipmentEvent::to)
                .containsExactly(tuple(null, EquipState.RUN)); // 처음 받은 상태도 이력 1건 (D-011)
        assertThat(service.drainStateChanges().isEmpty()).isTrue(); // 꺼낸 것은 다시 나오지 않는다
    }

    @Test
    void 같은_장비가_두_번_오면_1행이고_값은_마지막_것이다() {
        Instant first = clock.instant();
        handleState(msg.equipStatus(EQUIP, "RUN"));
        clock.advance(Duration.ofSeconds(1));
        handleState(msg.equipStatus(EQUIP, "IDLE"));

        StateBatch batch = service.drainStateChanges();

        assertThat(batch.equipments()).hasSize(1);
        Marked<EquipmentState> row = batch.equipments().get(0);
        assertThat(row.value().state()).isEqualTo(EquipState.IDLE); // 값은 마지막 것
        assertThat(row.markedAt()).isEqualTo(first); // 표시 시각은 처음 것
        assertThat(batch.events()).extracting(EquipmentEvent::from, EquipmentEvent::to)
                .containsExactly(tuple(null, EquipState.RUN), tuple(EquipState.RUN, EquipState.IDLE)); // 이력은 합치지 않는다
    }

    @Test
    void 같은_msg_id가_두_번_오면_중복이고_표시는_1번이다() {
        Msg status = msg.equipStatus(EQUIP, "RUN");
        assertThat(handleState(status)).isEqualTo(Status.ACCEPTED);
        assertThat(service.drainStateChanges().equipments()).hasSize(1);

        clock.advance(Duration.ofMillis(500));
        assertThat(handleState(status)).isEqualTo(Status.DUPLICATE);

        assertThat(service.drainStateChanges().isEmpty()).isTrue(); // 중복은 표시하지 않는다
    }

    @Test
    void 끊김_판정은_표시하고_설비_이력을_1건_남긴다() {
        handleState(msg.equipStatus(EQUIP, "RUN"));
        handleState(msg.lineStatus(ZONE, "RUN", 1, 2));
        handleState(msg.agvState(AGV, 1));
        service.drainStateChanges();

        clock.advance(Duration.ofSeconds(5)); // 판정 시간 5초 (TestMasterData)
        Instant lostAt = clock.instant();
        service.markCommLost();

        StateBatch batch = service.drainStateChanges();
        assertThat(batch.equipments()).extracting(m -> m.value().state(), Marked::markedAt)
                .containsExactly(tuple(EquipState.COMM_LOST, lostAt));
        assertThat(batch.lines()).extracting(m -> m.value().state(), Marked::markedAt)
                .containsExactly(tuple(LineCondition.COMM_LOST, lostAt));
        assertThat(batch.agvs()).extracting(m -> m.value().commLost(), Marked::markedAt)
                .containsExactly(tuple(true, lostAt));
        assertThat(batch.events()).extracting(EquipmentEvent::equipId, EquipmentEvent::from, EquipmentEvent::to,
                        EquipmentEvent::at)
                .containsExactly(tuple(EQUIP, EquipState.RUN, EquipState.COMM_LOST, lostAt));

        service.markCommLost(); // 이미 끊김이면 다시 표시하지 않는다
        assertThat(service.drainStateChanges().isEmpty()).isTrue();
    }

    @Test
    void 꺼낸_뒤_새_값이_오면_다음_꺼내기에_새_값이_나온다() {
        handleState(msg.equipStatus(EQUIP, "RUN"));
        StateBatch first = service.drainStateChanges();
        assertThat(first.equipments().get(0).value().state()).isEqualTo(EquipState.RUN);

        clock.advance(Duration.ofSeconds(1));
        Instant second = clock.instant();
        handleState(msg.equipStatus(EQUIP, "FAULT"));

        StateBatch next = service.drainStateChanges();
        assertThat(next.equipments()).extracting(m -> m.value().state(), Marked::markedAt)
                .containsExactly(tuple(EquipState.FAULT, second));
        assertThat(next.events()).extracting(EquipmentEvent::from, EquipmentEvent::to)
                .containsExactly(tuple(EquipState.RUN, EquipState.FAULT));
    }

    /** 저장이 실패하면(2-c) 꺼낸 묶음을 다시 넣는다. 처음 표시 시각은 그대로, 값은 메모리의 최신 값(D31·D35) */
    @Test
    void 다시_넣으면_처음_표시_시각이_그대로_유지된다() {
        Instant first = clock.instant();
        handleState(msg.equipStatus(EQUIP, "RUN"));
        handleState(msg.lineStatus(ZONE, "RUN", 1, 2));
        StateBatch failed = service.drainStateChanges(); // 저장 실패했다고 치자

        clock.advance(Duration.ofSeconds(1));
        handleState(msg.equipStatus(EQUIP, "IDLE")); // 그 사이 새 값
        service.requeueStateChanges(failed);

        StateBatch retry = service.drainStateChanges();
        assertThat(retry.equipments()).extracting(m -> m.value().state(), Marked::markedAt)
                .containsExactly(tuple(EquipState.IDLE, first)); // 새 값 + 처음 시각
        assertThat(retry.lines()).extracting(m -> m.value().zoneId(), Marked::markedAt)
                .containsExactly(tuple(ZONE, first));
        assertThat(retry.events()).extracting(EquipmentEvent::from, EquipmentEvent::to)
                .containsExactly(tuple(null, EquipState.RUN), tuple(EquipState.RUN, EquipState.IDLE)); // 되돌린 이력이 앞
    }

    /** immediate(기본): 지금처럼 메시지마다 바로 저장하고, 표시는 하지 않는다 */
    @Test
    void immediate_면_표시가_0이고_기존처럼_바로_저장한다() {
        RecordingRepository repository = new RecordingRepository();
        TrackingService immediate = new TrackingService(TestMasterData.basic(), clock, repository, List.of());

        Msg status = msg.equipStatus(EQUIP, "RUN");
        immediate.handle(status.topic(), status.json());
        Msg line = msg.lineStatus(ZONE, "RUN", 1, 2);
        immediate.handle(line.topic(), line.json());
        Msg agv = msg.agvState(AGV, 1);
        immediate.handle(agv.topic(), agv.json());
        clock.advance(Duration.ofSeconds(5));
        immediate.checkCommLost();

        assertThat(repository.calls).containsExactly(
                "equipment " + EQUIP, "line " + ZONE, "agv " + AGV, // 메시지마다 바로
                "equipment " + EQUIP, "line " + ZONE, "agv " + AGV); // 끊김 판정도 바로
        assertThat(immediate.drainStateChanges().isEmpty()).isTrue();
    }

    /** batch 전용 입구를 immediate 에서 부르면 설정·연결 실수다. 조용히 넘어가지 않고 바로 알린다 */
    @Test
    void immediate_에서_batch_입구를_부르면_예외다() {
        TrackingService immediate = new TrackingService(TestMasterData.basic(), clock);
        Msg status = msg.equipStatus(EQUIP, "RUN");

        assertThatThrownBy(() -> immediate.handleState(status.topic(), status.json()))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(immediate::markCommLost).isInstanceOf(IllegalStateException.class);
    }

    /** handleState 는 트랜잭션이 없으므로 사건(여러 표를 한 묶음으로 쓰는 것)은 받지 않는다(D33) */
    @Test
    void handleState_는_사건_토픽을_받지_않는다() {
        Msg event = msg.equipEvent(EQUIP, "judgment");

        assertThatThrownBy(() -> service.handleState(event.topic(), event.json()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * 같은 메시지를 immediate(handle)와 batch(handleState)에 넣으면 요약 값(recv·ok·dup·rej, 거부 이유, 지연)이 같다.
     * Runner 가 하듯 받기 전 received, 받은 뒤 handled 로 센다. stale 은 사건(FMS)에서만 나와 상태 입구로는 만들 수 없다.
     */
    @Test
    void 같은_메시지를_두_입구에_넣으면_요약_값이_같다() {
        TrackingService immediate = new TrackingService(TestMasterData.basic(), clock);
        IngestStats immediateStats = new IngestStats(immediate::rejectedCount, immediate.stateLatency());
        IngestStats batchStats = new IngestStats(service::rejectedCount, service.stateLatency());
        Msg status = msg.equipStatus(EQUIP, "RUN");
        List<Msg> messages = List.of(
                status,
                msg.lineStatus(ZONE, "RUN", 1, 2),
                msg.agvState(AGV, 1),
                msg.equipData("Q-CV1"),           // 상태 토픽이지만 지연은 기록하지 않는다(D20)
                status,                           // 중복
                msg.equipStatus("NO-SUCH-EQ", "RUN"), // 모르는 ID 거부
                msg.equipStatus(EQUIP, "RUN").with("ts", Messages.kst(clock.instant(), Duration.ofSeconds(60)))); // 미래 시각 거부

        for (Msg m : messages) {
            clock.advance(Duration.ofMillis(300)); // 지연 0.3초를 두 서비스에 똑같이
            count(immediateStats, m, immediate.handle(m.topic(), m.json()));
            count(batchStats, m, service.handleState(m.topic(), m.json()));
        }

        IngestStats.Snapshot batch = batchStats.snapshot();
        assertThat(batch.get("recv_state")).isEqualTo(7);
        assertThat(batch.get("ok_state")).isEqualTo(4);
        assertThat(batch.get("dup_state")).isEqualTo(1);
        assertThat(batch.get("rej_state")).isEqualTo(2);
        assertThat(batch.get("lat_n")).isEqualTo(3);
        assertThat(batchStats.summaryLine(Duration.ofSeconds(10)))
                .isEqualTo(immediateStats.summaryLine(Duration.ofSeconds(10))); // 지연 칸(lat_b)·거부 이유까지 줄 전체
    }

    private static void count(IngestStats stats, Msg m, HandleResult result) {
        IngestStats.Kind kind = IngestStats.kindOf(m.topic());
        stats.received(kind);
        stats.handled(kind, result);
    }

    private Status handleState(Msg m) {
        return service.handleState(m.topic(), m.json()).status();
    }
}
