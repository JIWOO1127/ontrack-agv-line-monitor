package com.sfaas3.team3.tracking.repository;

import com.sfaas3.team3.tracking.domain.AgvStatus;
import com.sfaas3.team3.tracking.domain.EquipEventEntry;
import com.sfaas3.team3.tracking.domain.EquipState;
import com.sfaas3.team3.tracking.domain.EquipmentEvent;
import com.sfaas3.team3.tracking.domain.EquipmentState;
import com.sfaas3.team3.tracking.domain.FmsTask;
import com.sfaas3.team3.tracking.domain.KitEvent;
import com.sfaas3.team3.tracking.domain.LineCondition;
import com.sfaas3.team3.tracking.domain.LineState;
import com.sfaas3.team3.tracking.domain.StateDurations;
import com.sfaas3.team3.tracking.domain.StepRecord;
import com.sfaas3.team3.tracking.domain.TaskAssignment;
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
import java.util.OptionalLong;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * M8 표(V2__create_tracking.sql), FMS task 표(V5__create_fms_task.sql),
 * 설비 이벤트 표(V6__create_equip_event_message.sql)의 JdbcTemplate 구현.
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

    // SQL 은 한 건 저장(save*)과 묶어 쓰기(save*States, #19)가 같이 쓴다. 두 길이 같은 행을 같은 모양으로 쓰게 한다.
    // 상태 표는 UPSERT(덮어쓰기)에 조건을 걸지 않는다: batch 모드에서 이 표를 쓰는 길은 저장 스레드 하나다(계획 D32).

    private static final String EQUIPMENT_STATE_UPSERT = """
            INSERT INTO equipment_state (equip_id, state, current_body_no, alarm_code, last_ts, last_received_at,
                                         state_since, run_ms, idle_ms, stop_ms, fault_ms, comm_lost_ms)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT (equip_id) DO UPDATE SET
                state = EXCLUDED.state, current_body_no = EXCLUDED.current_body_no,
                alarm_code = EXCLUDED.alarm_code, last_ts = EXCLUDED.last_ts,
                last_received_at = EXCLUDED.last_received_at, state_since = EXCLUDED.state_since,
                run_ms = EXCLUDED.run_ms, idle_ms = EXCLUDED.idle_ms, stop_ms = EXCLUDED.stop_ms,
                fault_ms = EXCLUDED.fault_ms, comm_lost_ms = EXCLUDED.comm_lost_ms
            """;

    // 이력은 쌓는다. 같은 (설비, 시각, 바뀐 상태)는 한 번만: 실패 뒤 다시 보내도 결과가 같다
    private static final String EQUIPMENT_EVENT_INSERT = """
            INSERT INTO equipment_event (equip_id, from_state, to_state, at, alarm_code)
            VALUES (?, ?, ?, ?, ?)
            ON CONFLICT (equip_id, at, to_state) DO NOTHING
            """;

    private static final String LINE_STATE_UPSERT = """
            INSERT INTO line_state (zone_id, state, occupied, capacity, stop_reason, last_ts, last_received_at)
            VALUES (?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT (zone_id) DO UPDATE SET
                state = EXCLUDED.state, occupied = EXCLUDED.occupied, capacity = EXCLUDED.capacity,
                stop_reason = EXCLUDED.stop_reason, last_ts = EXCLUDED.last_ts,
                last_received_at = EXCLUDED.last_received_at
            """;

    // jsonb 칸도 문자열을 ?로 넘기고 SQL에서 형 변환한다 (값을 SQL에 이어 붙이지 않음)
    private static final String AGV_STATE_UPSERT = """
            INSERT INTO agv_state (agv_id, x, y, theta, last_node_id, driving, battery_charge, order_id,
                                   loads, errors, comm_lost, last_header_id, last_ts, last_received_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?::jsonb, ?, ?, ?, ?)
            ON CONFLICT (agv_id) DO UPDATE SET
                x = EXCLUDED.x, y = EXCLUDED.y, theta = EXCLUDED.theta, last_node_id = EXCLUDED.last_node_id,
                driving = EXCLUDED.driving, battery_charge = EXCLUDED.battery_charge,
                order_id = EXCLUDED.order_id, loads = EXCLUDED.loads, errors = EXCLUDED.errors,
                comm_lost = EXCLUDED.comm_lost, last_header_id = EXCLUDED.last_header_id,
                last_ts = EXCLUDED.last_ts, last_received_at = EXCLUDED.last_received_at
            """;

    @Override
    public void saveEquipment(EquipmentState state, EquipmentEvent event) {
        jdbc.update(EQUIPMENT_STATE_UPSERT, equipmentArgs(state));
        if (event != null) {
            jdbc.update(EQUIPMENT_EVENT_INSERT, equipmentEventArgs(event));
        }
    }

    @Override
    public void saveLine(LineState state) {
        jdbc.update(LINE_STATE_UPSERT, lineArgs(state));
    }

    @Override
    public void saveAgv(AgvStatus status) {
        jdbc.update(AGV_STATE_UPSERT, agvArgs(status));
    }

    // ---------- 상태 묶어 쓰기 (#19) ----------
    // batchUpdate: 같은 SQL 에 값 묶음 여러 개를 한 번에 보낸다. 트랜잭션은 부르는 쪽(StateFlusher)이 연다.
    // 한 행이 실패하면 PostgreSQL 은 그 트랜잭션 전체를 중단 상태로 만든다 → 부르는 쪽이 롤백 뒤 행별로 다시 쓴다(D35).

    @Override
    public void saveEquipmentStates(List<EquipmentState> states) {
        batch(EQUIPMENT_STATE_UPSERT, states.stream().map(JdbcTrackingRepository::equipmentArgs).toList());
    }

    @Override
    public void saveEquipmentEvents(List<EquipmentEvent> events) {
        batch(EQUIPMENT_EVENT_INSERT, events.stream().map(JdbcTrackingRepository::equipmentEventArgs).toList());
    }

    @Override
    public void saveLineStates(List<LineState> states) {
        batch(LINE_STATE_UPSERT, states.stream().map(JdbcTrackingRepository::lineArgs).toList());
    }

    @Override
    public void saveAgvStates(List<AgvStatus> states) {
        batch(AGV_STATE_UPSERT, states.stream().map(this::agvArgs).toList());
    }

    /** 빈 묶음이면 DB 를 부르지 않는다 */
    private void batch(String sql, List<Object[]> rows) {
        if (!rows.isEmpty()) {
            jdbc.batchUpdate(sql, rows); // 값은 모두 ? 바인딩 (AGENTS.md §6)
        }
    }

    private static Object[] equipmentArgs(EquipmentState state) {
        StateDurations closed = state.closed();
        return new Object[] {
                state.equipId(), state.state().name(), state.currentBodyNo(), state.alarmCode(),
                time(state.lastTs()), time(state.lastReceivedAt()), time(state.stateSince()),
                closed.of(EquipState.RUN).toMillis(), closed.of(EquipState.IDLE).toMillis(),
                closed.of(EquipState.STOP).toMillis(), closed.of(EquipState.FAULT).toMillis(),
                closed.of(EquipState.COMM_LOST).toMillis()};
    }

    private static Object[] equipmentEventArgs(EquipmentEvent event) {
        return new Object[] {
                event.equipId(), event.from() == null ? null : event.from().name(), event.to().name(),
                time(event.at()), event.alarmCode()};
    }

    private static Object[] lineArgs(LineState state) {
        return new Object[] {
                state.zoneId(), state.state().name(), state.occupied(), state.capacity(), state.stopReason(),
                time(state.lastTs()), time(state.lastReceivedAt())};
    }

    private Object[] agvArgs(AgvStatus status) {
        return new Object[] {
                status.agvId(), status.x(), status.y(), status.theta(), status.lastNodeId(), status.driving(),
                status.batteryCharge(), status.orderId(),
                mapper.writeValueAsString(status.loads()), mapper.writeValueAsString(status.errors()),
                status.commLost(), status.lastHeaderId(), time(status.lastTs()), time(status.lastReceivedAt())};
    }

    // ---------- 복구 ----------

    @Override
    public TrackingSnapshot loadAll() {
        List<EquipmentState> equipments = jdbc.query(
                "SELECT * FROM equipment_state ORDER BY equip_id", (rs, n) -> equipment(rs));
        // 설비마다 최근 N개만 읽는다. 이력 전체를 읽지 않으므로 이력이 쌓여도 느려지지 않는다 (#37)
        // equip: 인덱스에서 다음 설비로 건너뛰며 설비 목록을 구한다 → LATERAL: 설비마다 인덱스로 최근 N개를 집는다
        List<EquipmentEvent> events = jdbc.query("""
                WITH RECURSIVE equip AS (
                    (SELECT equip_id FROM equipment_event ORDER BY equip_id LIMIT 1)
                    UNION ALL
                    SELECT next.equip_id FROM equip CROSS JOIN LATERAL (
                        SELECT e.equip_id FROM equipment_event e
                        WHERE e.equip_id > equip.equip_id ORDER BY e.equip_id LIMIT 1) next)
                SELECT recent.* FROM equip CROSS JOIN LATERAL (
                    SELECT * FROM equipment_event e
                    WHERE e.equip_id = equip.equip_id ORDER BY e.at DESC, e.id DESC LIMIT ?) recent
                ORDER BY recent.equip_id, recent.at, recent.id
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

    // ---------- FMS task (V5__create_fms_task.sql, T3-26 decision D-068) ----------

    @Override
    public void saveTask(FmsTask task, String msgId, String prevStatus) {
        // 1) 현재 상태. WHERE: revision이 더 클 때만 덮어쓴다 → DB에서도 옛 상태로 되돌아가지 않는다
        jdbc.update("""
                INSERT INTO fms_task (task_id, type, status, body_no, plan_id, plan_seq, spec, leg,
                                      from_station, to_station, kit_code, qty, agv_id, eta_s, block_cause,
                                      revision, ts, received_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (task_id) DO UPDATE SET
                    type = EXCLUDED.type, status = EXCLUDED.status, body_no = EXCLUDED.body_no,
                    plan_id = EXCLUDED.plan_id, plan_seq = EXCLUDED.plan_seq, spec = EXCLUDED.spec,
                    leg = EXCLUDED.leg, from_station = EXCLUDED.from_station, to_station = EXCLUDED.to_station,
                    kit_code = EXCLUDED.kit_code, qty = EXCLUDED.qty,
                    agv_id = EXCLUDED.agv_id, eta_s = EXCLUDED.eta_s, block_cause = EXCLUDED.block_cause,
                    revision = EXCLUDED.revision, ts = EXCLUDED.ts, received_at = EXCLUDED.received_at
                WHERE fms_task.revision < EXCLUDED.revision
                """,
                task.taskId(), task.type(), task.status(), task.bodyNo(), task.planId(), task.planSeq(),
                task.spec(), task.leg(), task.fromStation(), task.toStation(), task.kitCode(), task.qty(),
                task.agvId(), task.etaS(), task.blockCause(), task.revision(), time(task.ts()), time(task.receivedAt()));

        // 2) 상태 변화 이력. (task_id, revision)이나 msg_id가 이미 있으면 넣지 않는다 (ON CONFLICT 대상 없이 = 모든 UNIQUE)
        jdbc.update("""
                INSERT INTO fms_task_event (msg_id, task_id, revision, prev_status, status, agv_id, eta_s,
                                            block_cause, ts, received_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT DO NOTHING
                """,
                msgId, task.taskId(), task.revision(), prevStatus, task.status(), task.agvId(), task.etaS(),
                task.blockCause(), time(task.ts()), time(task.receivedAt()));
    }

    @Override
    public void saveAssignment(TaskAssignment a) {
        // 배정 메시지마다 1행. task보다 먼저 와도 저장한다(외래 키 없음). 같은 msg_id는 한 번만
        jdbc.update("""
                INSERT INTO fms_task_assignment (msg_id, task_id, agv_id, prev_agv_id, reason, detail,
                                                 ts, received_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (msg_id) DO NOTHING
                """,
                a.msgId(), a.taskId(), a.agvId(), a.prevAgvId(), a.reason(), a.detail(),
                time(a.ts()), time(a.receivedAt()));
    }

    /** 진행 중인 task 전부 + finishedAfter 뒤에 끝난 task. 배정은 그 task들과 최근 배정 중 task마다 마지막 1건 */
    @Override
    public TaskSnapshot loadTasks(Instant finishedAfter) {
        List<FmsTask> tasks = jdbc.query("""
                SELECT * FROM fms_task
                WHERE status NOT IN ('COMPLETED', 'CANCELLED', 'FAILED') OR received_at > ?
                ORDER BY task_id
                """, (rs, n) -> task(rs), time(finishedAfter));
        // DISTINCT ON: task마다 ORDER BY의 첫 줄(가장 늦은 ts)만 남긴다 (PostgreSQL)
        List<TaskAssignment> assignments = jdbc.query("""
                SELECT DISTINCT ON (a.task_id) a.*
                FROM fms_task_assignment a
                WHERE a.received_at > ?
                   OR a.task_id IN (SELECT t.task_id FROM fms_task t
                                    WHERE t.status NOT IN ('COMPLETED', 'CANCELLED', 'FAILED') OR t.received_at > ?)
                ORDER BY a.task_id, a.ts DESC, a.id DESC
                """, (rs, n) -> new TaskAssignment(
                        rs.getString("msg_id"),
                        rs.getString("task_id"),
                        rs.getString("agv_id"),
                        rs.getString("prev_agv_id"),
                        rs.getString("reason"),
                        rs.getString("detail"),
                        instant(rs, "ts"),
                        instant(rs, "received_at")),
                time(finishedAfter), time(finishedAfter));
        return new TaskSnapshot(tasks, assignments);
    }

    private static FmsTask task(ResultSet rs) throws SQLException {
        return new FmsTask(
                rs.getString("task_id"),
                rs.getString("type"),
                rs.getString("status"),
                rs.getString("body_no"),
                rs.getString("plan_id"),
                rs.getObject("plan_seq", Integer.class), // null 칸은 null로 (getInt는 0이 된다)
                rs.getString("spec"),
                rs.getObject("leg", Integer.class),
                rs.getString("from_station"),
                rs.getString("to_station"),
                rs.getString("kit_code"),
                rs.getObject("qty", Integer.class),
                rs.getString("agv_id"),
                rs.getObject("eta_s", Integer.class),
                rs.getString("block_cause"),
                rs.getLong("revision"),
                instant(rs, "ts"),
                instant(rs, "received_at"));
    }

    // ---------- 설비 이벤트 (T3-47) ----------

    @Override
    public OptionalLong saveEquipEvent(EquipEventEntry e) {
        // 이벤트 메시지마다 1행. 같은 msg_id는 한 번만 (UNIQUE(msg_id) + ON CONFLICT DO NOTHING).
        // RETURNING: 새로 넣은 행만 id가 돌아온다. 이미 있던 msg_id면 0행 → 중복 (T3-64)
        List<Long> ids = jdbc.query("""
                INSERT INTO equip_event_message (msg_id, equip_id, event_type, body_no, result, ng_code,
                                                 alarm_code, kit_code, qty, stock, ts, received_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (msg_id) DO NOTHING
                RETURNING id
                """, (rs, n) -> rs.getLong("id"),
                e.msgId(), e.equipId(), e.eventType(), e.bodyNo(), e.result(), e.ngCode(),
                e.alarmCode(), e.kitCode(), e.qty(), e.stock(), time(e.ts()), time(e.receivedAt()));
        return ids.isEmpty() ? OptionalLong.empty() : OptionalLong.of(ids.getFirst());
    }

    /** 설비·키트마다 ts가 가장 늦은 키트 이벤트, 같은 ts면 먼저 저장된 것(id 작은 것) (T3-64) */
    @Override
    public List<KitEvent> loadLatestKitEvents() {
        // latest: (설비, 키트)마다 가장 늦은 ts만 먼저 구한다(키트 이벤트 전부를 정렬하지 않는다) → 그 행을 인덱스로 다시 찾는다 (#37)
        // DISTINCT ON: 같은 ts가 여럿이면 id가 작은 첫 줄만 남긴다 (PostgreSQL). 셀로 합치는 일은 기준정보를 아는 서비스가 한다
        // 표는 한 번 다 읽으므로 이력이 쌓이면 여전히 느려진다. 없애려면 (설비, 키트, ts) 인덱스가 필요하다
        return jdbc.query("""
                SELECT DISTINCT ON (m.equip_id, m.kit_code) m.id, m.msg_id, m.equip_id, m.kit_code, m.stock, m.ts
                FROM (SELECT equip_id, kit_code, max(ts) AS ts FROM equip_event_message
                      WHERE event_type IN ('KIT_CONSUMED', 'KIT_SUPPLIED')
                        AND kit_code IS NOT NULL AND stock IS NOT NULL
                      GROUP BY equip_id, kit_code) latest
                JOIN equip_event_message m
                  ON m.equip_id = latest.equip_id AND m.ts = latest.ts AND m.kit_code = latest.kit_code
                WHERE m.event_type IN ('KIT_CONSUMED', 'KIT_SUPPLIED') AND m.stock IS NOT NULL
                ORDER BY m.equip_id, m.kit_code, m.id
                """, (rs, n) -> new KitEvent(
                        rs.getLong("id"),
                        rs.getString("msg_id"),
                        rs.getString("equip_id"),
                        rs.getString("kit_code"),
                        rs.getInt("stock"),
                        instant(rs, "ts")));
    }

    /** 설비마다 ts가 늦은 perEquip개. 결과는 설비별로 ts 순서(오래된 것부터) */
    @Override
    public List<EquipEventEntry> loadRecentEquipEvents(int perEquip) {
        // loadAll의 설비 상태 이력과 같은 방식: 설비 목록을 건너뛰며 구하고, 설비마다 인덱스로 perEquip개만 집는다 (#37)
        return jdbc.query("""
                WITH RECURSIVE equip AS (
                    (SELECT equip_id FROM equip_event_message ORDER BY equip_id LIMIT 1)
                    UNION ALL
                    SELECT next.equip_id FROM equip CROSS JOIN LATERAL (
                        SELECT m.equip_id FROM equip_event_message m
                        WHERE m.equip_id > equip.equip_id ORDER BY m.equip_id LIMIT 1) next)
                SELECT recent.* FROM equip CROSS JOIN LATERAL (
                    SELECT * FROM equip_event_message m
                    WHERE m.equip_id = equip.equip_id ORDER BY m.ts DESC, m.id DESC LIMIT ?) recent
                ORDER BY recent.equip_id, recent.ts, recent.id
                """, (rs, n) -> new EquipEventEntry(
                        rs.getString("msg_id"),
                        rs.getString("equip_id"),
                        rs.getString("event_type"),
                        rs.getString("body_no"),
                        rs.getString("result"),
                        rs.getString("ng_code"),
                        rs.getString("alarm_code"),
                        rs.getString("kit_code"),
                        rs.getObject("qty", Integer.class),   // null 칸은 null로 (getInt는 0이 된다)
                        rs.getObject("stock", Integer.class),
                        instant(rs, "ts"),
                        instant(rs, "received_at")),
                perEquip);
    }

    @Override
    public java.util.Optional<Instant> lastTaskTs() {
        // 행이 없으면 max 는 NULL 1행. 고정 SQL 이라 바인딩할 값이 없다
        List<Instant> ts = jdbc.query("SELECT max(ts) AS ts FROM fms_task", (rs, n) -> instant(rs, "ts"));
        return ts.isEmpty() ? java.util.Optional.empty() : java.util.Optional.ofNullable(ts.get(0));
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
