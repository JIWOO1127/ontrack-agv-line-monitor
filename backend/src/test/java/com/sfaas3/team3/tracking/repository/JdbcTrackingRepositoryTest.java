package com.sfaas3.team3.tracking.repository;

import static com.sfaas3.team3.tracking.support.TrackingDb.count;
import static org.assertj.core.api.Assertions.assertThat;

import com.sfaas3.team3.tracking.domain.AgvStatus;
import com.sfaas3.team3.tracking.domain.EquipState;
import com.sfaas3.team3.tracking.domain.EquipmentEvent;
import com.sfaas3.team3.tracking.domain.EquipmentState;
import com.sfaas3.team3.tracking.domain.LineCondition;
import com.sfaas3.team3.tracking.domain.LineState;
import com.sfaas3.team3.tracking.domain.StateDurations;
import com.sfaas3.team3.tracking.domain.StepRecord;
import com.sfaas3.team3.tracking.domain.Vehicle;
import com.sfaas3.team3.tracking.domain.WorkOrderEvent;
import com.sfaas3.team3.tracking.dto.AgvStateMessage.AgvError;
import com.sfaas3.team3.tracking.dto.AgvStateMessage.Load;
import com.sfaas3.team3.tracking.support.TrackingDb;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import com.sfaas3.team3.tracking.support.RequiresDocker;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * 통합 I1(같은 데이터 두 번 → 1줄), I2(timestamptz) — 실제 PostgreSQL 17 + 운영 마이그레이션.
 * Docker가 없는 PC에서는 건너뛰고, CI에서는 항상 돈다(@RequiresDocker, decision D-048).
 */
@Testcontainers
@RequiresDocker
class JdbcTrackingRepositoryTest {

    private static final String BODY = "PV5-261116-0001";
    /** 계약 1장 예시 시각. 보낼 때 +09:00 */
    private static final Instant T0 = OffsetDateTime.parse("2026-11-16T10:15:30.120+09:00").toInstant();
    private static final Instant T0_RECEIVED = T0.plusMillis(80);

    @Container
    static final PostgreSQLContainer PG = TrackingDb.container();

    private static JdbcTemplate jdbc;
    private JdbcTrackingRepository repository;

    @BeforeAll
    static void migrate() {
        jdbc = TrackingDb.migrate(PG);
    }

    @BeforeEach
    void setUp() {
        TrackingDb.clear(jdbc);
        repository = new JdbcTrackingRepository(jdbc);
    }

    @Test
    void I1_같은_차량_이벤트를_두_번_저장해도_한_줄() {
        Vehicle registered = Vehicle.registered(BODY, "CARGO", "PLAN-261116-01", 3, T0);
        WorkOrderEvent register = WorkOrderEvent.registered(
                "msg-1", BODY, "CARGO", "PLAN-261116-01", 3, T0, T0_RECEIVED);

        repository.saveVehicle(registered, register);
        repository.saveVehicle(registered, register);

        assertThat(count(jdbc, "work_order")).isEqualTo(1);
        assertThat(count(jdbc, "work_order_event")).isEqualTo(1);

        Instant t1 = T0.plusSeconds(10);
        Vehicle arrived = registered.addStep(StepRecord.arrived("M1", 1, t1));
        WorkOrderEvent arrive = WorkOrderEvent.step("msg-2", BODY, "M1", "ARRIVE", 1, null, null, t1, t1);

        repository.saveVehicle(arrived, arrive);
        repository.saveVehicle(arrived, arrive);

        assertThat(count(jdbc, "work_order_step")).isEqualTo(1);
        assertThat(count(jdbc, "work_order_event")).isEqualTo(2);
    }

    @Test
    void I1_msg_id만_다른_같은_단계는_자연키로_한_줄() {
        Vehicle registered = Vehicle.registered(BODY, "CARGO", "PLAN-261116-01", 3, T0);
        repository.saveVehicle(registered, WorkOrderEvent.registered(
                "msg-1", BODY, "CARGO", "PLAN-261116-01", 3, T0, T0_RECEIVED));
        repository.saveVehicle(registered, WorkOrderEvent.registered(
                "msg-1-resent", BODY, "CARGO", "PLAN-261116-01", 3, T0, T0_RECEIVED));

        assertThat(count(jdbc, "work_order_event")).isEqualTo(1);
    }

    @Test
    void I1_같은_설비_상태_변화를_두_번_저장해도_한_줄() {
        EquipmentState state = EquipmentState.first("S1-PLC1", EquipState.RUN, BODY, null, T0, T0_RECEIVED);
        EquipmentEvent event = new EquipmentEvent("S1-PLC1", null, EquipState.RUN, T0, null);

        repository.saveEquipment(state, event);
        repository.saveEquipment(state, event);

        assertThat(count(jdbc, "equipment_state")).isEqualTo(1);
        assertThat(count(jdbc, "equipment_event")).isEqualTo(1);
    }

    @Test
    void I1_라인과_AGV_상태를_두_번_저장해도_한_줄() {
        repository.saveLine(bufferLine());
        repository.saveLine(bufferLine());
        repository.saveAgv(agv());
        repository.saveAgv(agv());

        assertThat(count(jdbc, "line_state")).isEqualTo(1);
        assertThat(count(jdbc, "agv_state")).isEqualTo(1);
    }

    @Test
    void I2_timestamptz로_저장한_시각은_시간대까지_같은_시각으로_읽힌다() {
        repository.saveEquipment(
                EquipmentState.first("S1-PLC1", EquipState.RUN, BODY, null, T0, T0_RECEIVED), null);

        // 다시 읽은 값이 같은 순간이다 (JVM·DB 세션 시간대와 상관없이)
        assertThat(repository.loadAll().equipments().get(0).lastTs()).isEqualTo(T0);
        // DB 안에서 KST로 보면 보낸 시각 그대로, UTC로 보면 9시간 앞
        assertThat(jdbc.queryForObject(
                "SELECT to_char(last_ts AT TIME ZONE 'Asia/Seoul', 'YYYY-MM-DD\"T\"HH24:MI:SS.MS') FROM equipment_state",
                String.class)).isEqualTo("2026-11-16T10:15:30.120");
        assertThat(jdbc.queryForObject(
                "SELECT to_char(last_ts AT TIME ZONE 'UTC', 'YYYY-MM-DD\"T\"HH24:MI:SS.MS') FROM equipment_state",
                String.class)).isEqualTo("2026-11-16T01:15:30.120");
    }

    @Test
    void 저장한_상태를_모두_다시_읽는다() {
        StateDurations closed = StateDurations.empty()
                .plus(EquipState.RUN, Duration.ofMinutes(30))
                .plus(EquipState.FAULT, Duration.ofMinutes(10));
        EquipmentState equipment = new EquipmentState(
                "S2-EQ1", EquipState.IDLE, null, null, T0, T0_RECEIVED, T0_RECEIVED, closed);
        repository.saveEquipment(equipment, new EquipmentEvent("S2-EQ1", EquipState.FAULT, EquipState.IDLE, T0, null));
        repository.saveLine(bufferLine());
        repository.saveAgv(agv());
        Vehicle registered = Vehicle.registered(BODY, "CARGO", "PLAN-261116-01", 3, T0);
        WorkOrderEvent register = WorkOrderEvent.registered(
                "msg-1", BODY, "CARGO", "PLAN-261116-01", 3, T0, T0_RECEIVED);
        repository.saveVehicle(registered, register);

        TrackingSnapshot snapshot = repository.loadAll();

        assertThat(snapshot.equipments()).containsExactly(equipment);
        assertThat(snapshot.equipmentEvents())
                .containsExactly(new EquipmentEvent("S2-EQ1", EquipState.FAULT, EquipState.IDLE, T0, null));
        assertThat(snapshot.lines()).containsExactly(bufferLine());
        // 남은 노드·엣지 수는 저장하지 않는다: 복구하면 모름(null), 다음 state에서 채워진다 (decision D-064)
        assertThat(snapshot.agvs()).containsExactly(agv(null, null));
        assertThat(snapshot.vehicleEvents()).containsExactly(register);
    }

    // #3 agv_state.order_id 길이. a(40자)와 b(41자)는 orderId만 다르다: b만 실패하면 넘친 칸은 order_id다
    @Test
    void a_orderId_40자가_든_AGV_상태가_저장된다() {
        String orderId = "PARK-STAGE-S2-AGV-B01-1796317409715-1101"; // FMS 모양, 번호 4자리
        assertThat(orderId).hasSize(40);

        repository.saveAgv(agvWithOrder(orderId));

        assertThat(repository.loadAll().agvs()).containsExactly(agvWithOrder(orderId));
    }

    @Test
    void b_FMS_PARK_STAGE_모양_41자_orderId가_든_AGV_상태가_저장된다() {
        // 번호가 10,000을 넘으면 41자가 된다 (loadtest-missing-events.md §11)
        String orderId = parkStageOrderId("S2", "AGV-B01", 1796317409715L, 10000);
        assertThat(orderId).isEqualTo("PARK-STAGE-S2-AGV-B01-1796317409715-10000").hasSize(41);

        repository.saveAgv(agvWithOrder(orderId));

        assertThat(repository.loadAll().agvs()).containsExactly(agvWithOrder(orderId));
    }

    @Test
    void orderId_64자_경계값이_든_AGV_상태가_저장된다() {
        String orderId = "O".repeat(64); // fms_task.task_id varchar(64)와 같은 길이
        assertThat(orderId).hasSize(64);

        repository.saveAgv(agvWithOrder(orderId));

        assertThat(repository.loadAll().agvs()).containsExactly(agvWithOrder(orderId));
    }

    @Test
    void 같은_41자_orderId_AGV_상태를_두_번_저장해도_한_줄이고_값이_같다() {
        AgvStatus state = agvWithOrder(parkStageOrderId("S2", "AGV-B01", 1796317409715L, 10000));

        repository.saveAgv(state);
        repository.saveAgv(state);

        assertThat(count(jdbc, "agv_state")).isEqualTo(1);
        assertThat(repository.loadAll().agvs()).containsExactly(state);
    }

    /** FMS PARK-STAGE order ID와 같은 모양 (fms FmsMqttHandler.java:1469-1470) */
    private static String parkStageOrderId(String cellId, String agvId, long epochMillis, int seq) {
        return "PARK-STAGE-" + cellId + "-" + agvId + "-" + epochMillis + "-" + seq;
    }

    /** 남은 노드·엣지 수는 저장하지 않으므로 null로 둔다: 다시 읽은 값과 그대로 비교할 수 있다 */
    private static AgvStatus agvWithOrder(String orderId) {
        return new AgvStatus("AGV-B01", 12.5, 30.0, 1.57, "N-BF-OUT", true, 82.5, orderId,
                List.of(new Load("PV5-261116-0001", "BODY")),
                List.of(new AgvError("ROUTE_BLOCKED", "WARNING", "앞 AGV 대기")),
                null, null, false, 42, T0, T0_RECEIVED);
    }

    private static LineState bufferLine() {
        return new LineState("BF", LineCondition.RUN, 1, 2, null, T0, T0_RECEIVED);
    }

    private static AgvStatus agv() {
        return agv(2, 1);
    }

    private static AgvStatus agv(Integer remainingNodes, Integer remainingEdges) {
        return new AgvStatus("AGV-B01", 12.5, 30.0, 1.57, "N-BF-OUT", true, 82.5, "T-000123",
                List.of(new Load("PV5-261116-0001", "BODY")),
                List.of(new AgvError("ROUTE_BLOCKED", "WARNING", "앞 AGV 대기")),
                remainingNodes, remainingEdges, false, 42, T0, T0_RECEIVED);
    }
}
