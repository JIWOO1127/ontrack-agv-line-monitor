package com.sfaas3.team3.tracking.repository;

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
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * M8 표(V2__create_tracking.sql)의 JdbcTemplate 구현.
 * - SQL은 모두 파라미터 바인딩(?)만 쓴다 (AGENTS.md §6).
 * - 상태 표는 ON CONFLICT DO UPDATE(덮어쓰기), 이력 표는 ON CONFLICT DO NOTHING(처음 것만)이라
 *   같은 값을 두 번 저장해도 결과가 같다.
 * - 트랜잭션은 호출하는 TrackingService가 연다 (AGENTS.md §5 "@Transactional은 Service에").
 */
public class JdbcTrackingRepository implements TrackingRepository {

    /** 설비별로 복구할 최근 이력 수 (EquipmentTracker.RECENT_EVENTS와 같음, 인터페이스 계약 4장) */
    static final int RECENT_EQUIPMENT_EVENTS = 20;

    private static final TypeReference<List<Load>> LOADS = new TypeReference<>() { };
    private static final TypeReference<List<AgvError>> ERRORS = new TypeReference<>() { };

    private final JdbcTemplate jdbc;
    private final JsonMapper mapper = JsonMapper.builder().build();

    public JdbcTrackingRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // ---------- 차량 ----------

    @Override
    public void saveVehicle(Vehicle vehicle, WorkOrderEvent event) {
        // 1) 차량 현재 상태. 이벤트 표가 body_no를 참조(FK)하므로 먼저 둔다
        jdbc.update("""
                INSERT INTO work_order (body_no, spec, plan_id, plan_seq, status, out_of_order,
                                        registered_at, completed_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (body_no) DO UPDATE SET
                    spec = EXCLUDED.spec, plan_id = EXCLUDED.plan_id, plan_seq = EXCLUDED.plan_seq,
                    status = EXCLUDED.status, out_of_order = EXCLUDED.out_of_order,
                    registered_at = EXCLUDED.registered_at, completed_at = EXCLUDED.completed_at,
                    updated_at = EXCLUDED.updated_at
                """,
                vehicle.bodyNo(), vehicle.spec(), vehicle.planId(), vehicle.planSeq(),
                vehicle.completed() ? "DONE" : "IN_PROGRESS", vehicle.outOfOrder(),
                time(vehicle.registeredAt()), time(vehicle.completedAt()), time(event.receivedAt()));

        // 2) 받은 이벤트. msg_id나 자연키가 이미 있으면 넣지 않는다 (ON CONFLICT 대상 없이 = 모든 UNIQUE)
        jdbc.update("""
                INSERT INTO work_order_event (msg_id, event_type, body_no, spec, plan_id, plan_seq,
                                              step_id, phase, round, result, ng_code, ts, received_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT DO NOTHING
                """,
                event.msgId(), event.eventType(), event.bodyNo(), event.spec(), event.planId(), event.planSeq(),
                event.stepId(), event.phase(), event.round(), event.result(), event.ngCode(),
                time(event.ts()), time(event.receivedAt()));

        // 3) 이 이벤트의 공정 상태 = 그 공정의 가장 최근 회차
        if (event.isStep()) {
            vehicle.latestStep(event.stepId()).ifPresent(step -> saveStep(vehicle.bodyNo(), step, event.receivedAt()));
        }
    }

    private void saveStep(String bodyNo, StepRecord step, Instant updatedAt) {
        jdbc.update("""
                INSERT INTO work_order_step (body_no, step_id, round, last_phase, result, ng_code, out_of_order,
                                             arrived_at, started_at, ended_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (body_no, step_id) DO UPDATE SET
                    round = EXCLUDED.round, last_phase = EXCLUDED.last_phase, result = EXCLUDED.result,
                    ng_code = EXCLUDED.ng_code, out_of_order = EXCLUDED.out_of_order,
                    arrived_at = EXCLUDED.arrived_at, started_at = EXCLUDED.started_at,
                    ended_at = EXCLUDED.ended_at, updated_at = EXCLUDED.updated_at
                """,
                bodyNo, step.stepId(), step.round(), lastPhase(step), step.result(), step.ngCode(),
                step.outOfOrder(), time(step.arrivedAt()), time(step.startedAt()), time(step.endedAt()),
                time(updatedAt));
    }

    /** 가장 늦은 단계. 순서가 뒤바뀌어 도착해도 END가 있으면 END다 */
    private static String lastPhase(StepRecord step) {
        if (step.endedAt() != null) {
            return "END";
        }
        return step.startedAt() != null ? "START" : "ARRIVE";
    }

    // ---------- 설비·라인·AGV ----------

    @Override
    public void saveEquipment(EquipmentState state, EquipmentEvent event) {
        StateDurations closed = state.closed();
        jdbc.update("""
                INSERT INTO equipment_state (equip_id, state, current_body_no, alarm_code, last_ts, last_received_at,
                                             state_since, run_ms, idle_ms, stop_ms, fault_ms, comm_lost_ms)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (equip_id) DO UPDATE SET
                    state = EXCLUDED.state, current_body_no = EXCLUDED.current_body_no,
                    alarm_code = EXCLUDED.alarm_code, last_ts = EXCLUDED.last_ts,
                    last_received_at = EXCLUDED.last_received_at, state_since = EXCLUDED.state_since,
                    run_ms = EXCLUDED.run_ms, idle_ms = EXCLUDED.idle_ms, stop_ms = EXCLUDED.stop_ms,
                    fault_ms = EXCLUDED.fault_ms, comm_lost_ms = EXCLUDED.comm_lost_ms
                """,
                state.equipId(), state.state().name(), state.currentBodyNo(), state.alarmCode(),
                time(state.lastTs()), time(state.lastReceivedAt()), time(state.stateSince()),
                closed.of(EquipState.RUN).toMillis(), closed.of(EquipState.IDLE).toMillis(),
                closed.of(EquipState.STOP).toMillis(), closed.of(EquipState.FAULT).toMillis(),
                closed.of(EquipState.COMM_LOST).toMillis());
        if (event != null) {
            jdbc.update("""
                    INSERT INTO equipment_event (equip_id, from_state, to_state, at, alarm_code)
                    VALUES (?, ?, ?, ?, ?)
                    ON CONFLICT (equip_id, at, to_state) DO NOTHING
                    """,
                    event.equipId(), event.from() == null ? null : event.from().name(), event.to().name(),
                    time(event.at()), event.alarmCode());
        }
    }

    @Override
    public void saveLine(LineState state) {
        jdbc.update("""
                INSERT INTO line_state (zone_id, state, occupied, capacity, stop_reason, last_ts, last_received_at)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (zone_id) DO UPDATE SET
                    state = EXCLUDED.state, occupied = EXCLUDED.occupied, capacity = EXCLUDED.capacity,
                    stop_reason = EXCLUDED.stop_reason, last_ts = EXCLUDED.last_ts,
                    last_received_at = EXCLUDED.last_received_at
                """,
                state.zoneId(), state.state().name(), state.occupied(), state.capacity(), state.stopReason(),
                time(state.lastTs()), time(state.lastReceivedAt()));
    }

    @Override
    public void saveAgv(AgvStatus status) {
        // jsonb 칸도 문자열을 ?로 넘기고 SQL에서 형 변환한다 (값을 SQL에 이어 붙이지 않음)
        jdbc.update("""
                INSERT INTO agv_state (agv_id, x, y, theta, last_node_id, driving, battery_charge, order_id,
                                       loads, errors, comm_lost, last_header_id, last_ts, last_received_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?::jsonb, ?, ?, ?, ?)
                ON CONFLICT (agv_id) DO UPDATE SET
                    x = EXCLUDED.x, y = EXCLUDED.y, theta = EXCLUDED.theta, last_node_id = EXCLUDED.last_node_id,
                    driving = EXCLUDED.driving, battery_charge = EXCLUDED.battery_charge,
                    order_id = EXCLUDED.order_id, loads = EXCLUDED.loads, errors = EXCLUDED.errors,
                    comm_lost = EXCLUDED.comm_lost, last_header_id = EXCLUDED.last_header_id,
                    last_ts = EXCLUDED.last_ts, last_received_at = EXCLUDED.last_received_at
                """,
                status.agvId(), status.x(), status.y(), status.theta(), status.lastNodeId(), status.driving(),
                status.batteryCharge(), status.orderId(),
                mapper.writeValueAsString(status.loads()), mapper.writeValueAsString(status.errors()),
                status.commLost(), status.lastHeaderId(), time(status.lastTs()), time(status.lastReceivedAt()));
    }

    // ---------- 복구 ----------

    @Override
    public TrackingSnapshot loadAll() {
        List<EquipmentState> equipments = jdbc.query(
                "SELECT * FROM equipment_state ORDER BY equip_id", (rs, n) -> equipment(rs));
        // 설비마다 최근 N개만. 창 함수로 설비별 최신 순 번호를 매겨 자른다
        List<EquipmentEvent> events = jdbc.query("""
                SELECT equip_id, from_state, to_state, at, alarm_code FROM (
                    SELECT e.*, row_number() OVER (PARTITION BY equip_id ORDER BY at DESC, id DESC) AS rn
                    FROM equipment_event e) recent
                WHERE rn <= ?
                ORDER BY equip_id, at, id
                """, (rs, n) -> new EquipmentEvent(
                        rs.getString("equip_id"),
                        equipState(rs.getString("from_state")),
                        equipState(rs.getString("to_state")),
                        instant(rs, "at"),
                        rs.getString("alarm_code")),
                RECENT_EQUIPMENT_EVENTS);
        List<LineState> lines = jdbc.query("SELECT * FROM line_state ORDER BY zone_id", (rs, n) -> new LineState(
                rs.getString("zone_id"),
                LineCondition.valueOf(rs.getString("state")),
                rs.getObject("occupied", Integer.class),
                rs.getObject("capacity", Integer.class),
                rs.getString("stop_reason"),
                instant(rs, "last_ts"),
                instant(rs, "last_received_at")));
        List<AgvStatus> agvs = jdbc.query("SELECT * FROM agv_state ORDER BY agv_id", (rs, n) -> agv(rs));
        List<WorkOrderEvent> vehicleEvents = jdbc.query(
                "SELECT * FROM work_order_event ORDER BY id", (rs, n) -> new WorkOrderEvent(
                        rs.getString("msg_id"),
                        rs.getString("event_type"),
                        rs.getString("body_no"),
                        rs.getString("spec"),
                        rs.getString("plan_id"),
                        rs.getObject("plan_seq", Integer.class),
                        rs.getString("step_id"),
                        rs.getString("phase"),
                        rs.getObject("round", Integer.class),
                        rs.getString("result"),
                        rs.getString("ng_code"),
                        instant(rs, "ts"),
                        instant(rs, "received_at")));
        return new TrackingSnapshot(equipments, events, lines, agvs, vehicleEvents);
    }

    private static EquipmentState equipment(ResultSet rs) throws SQLException {
        // 0인 상태는 넣지 않는다. 메모리의 StateDurations도 한 번도 없던 상태는 들고 있지 않다
        Map<EquipState, Duration> totals = new EnumMap<>(EquipState.class);
        putIfPositive(totals, EquipState.RUN, rs.getLong("run_ms"));
        putIfPositive(totals, EquipState.IDLE, rs.getLong("idle_ms"));
        putIfPositive(totals, EquipState.STOP, rs.getLong("stop_ms"));
        putIfPositive(totals, EquipState.FAULT, rs.getLong("fault_ms"));
        putIfPositive(totals, EquipState.COMM_LOST, rs.getLong("comm_lost_ms"));
        return new EquipmentState(
                rs.getString("equip_id"),
                EquipState.valueOf(rs.getString("state")),
                rs.getString("current_body_no"),
                rs.getString("alarm_code"),
                instant(rs, "last_ts"),
                instant(rs, "last_received_at"),
                instant(rs, "state_since"),
                new StateDurations(totals));
    }

    private AgvStatus agv(ResultSet rs) throws SQLException {
        return new AgvStatus(
                rs.getString("agv_id"),
                rs.getObject("x", Double.class),
                rs.getObject("y", Double.class),
                rs.getObject("theta", Double.class),
                rs.getString("last_node_id"),
                rs.getBoolean("driving"),
                rs.getDouble("battery_charge"),
                rs.getString("order_id"),
                mapper.readValue(rs.getString("loads"), LOADS),
                mapper.readValue(rs.getString("errors"), ERRORS),
                null, // 남은 노드·엣지 수는 저장하지 않는다: 복구 뒤 다음 state까지 모름 (D-064, 저장은 V4 변경안)
                null,
                rs.getBoolean("comm_lost"),
                rs.getLong("last_header_id"),
                instant(rs, "last_ts"),
                instant(rs, "last_received_at"));
    }

    private static void putIfPositive(Map<EquipState, Duration> totals, EquipState state, long millis) {
        if (millis > 0) {
            totals.put(state, Duration.ofMillis(millis));
        }
    }

    private static EquipState equipState(String value) {
        return value == null ? null : EquipState.valueOf(value);
    }

    /** Instant → timestamptz. PostgreSQL 드라이버는 OffsetDateTime을 timestamptz로 바인딩한다 */
    private static OffsetDateTime time(Instant instant) {
        return instant == null ? null : instant.atOffset(ZoneOffset.UTC);
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }
}
