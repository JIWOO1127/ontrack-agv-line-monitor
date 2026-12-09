package com.sfaas3.team3.tracking.repository;

import static com.sfaas3.team3.tracking.support.TrackingDb.count;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sfaas3.team3.tracking.domain.AgvStatus;
import com.sfaas3.team3.tracking.domain.EquipState;
import com.sfaas3.team3.tracking.domain.EquipmentEvent;
import com.sfaas3.team3.tracking.domain.EquipmentState;
import com.sfaas3.team3.tracking.domain.LineCondition;
import com.sfaas3.team3.tracking.domain.LineState;
import com.sfaas3.team3.tracking.domain.StateDurations;
import com.sfaas3.team3.tracking.dto.AgvStateMessage.AgvError;
import com.sfaas3.team3.tracking.dto.AgvStateMessage.Load;
import com.sfaas3.team3.tracking.support.RequiresDocker;
import com.sfaas3.team3.tracking.support.TrackingDb;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * 상태 묶어 쓰기 저장소 메서드 (#19, 계획 PR2 2-a). 실제 PostgreSQL 17 + 운영 마이그레이션.
 * 묶음 저장은 부르는 쪽이 연 트랜잭션 안에서 돈다(StateFlusher, 2-c). 그래서 실패 시험도 트랜잭션 안에서 한다.
 * Docker가 없는 PC에서는 건너뛰고, CI에서는 항상 돈다(@RequiresDocker, decision D-048).
 */
@Testcontainers
@RequiresDocker
class JdbcStateBatchPostgresTest {

    private static final Instant T0 = Instant.parse("2026-12-09T01:00:00.120Z");
    private static final Instant T0_RECEIVED = T0.plusMillis(80);

    @Container
    static final PostgreSQLContainer PG = TrackingDb.container();

    private static JdbcTemplate jdbc;
    private static TransactionTemplate tx;
    private JdbcTrackingRepository repository;

    @BeforeAll
    static void migrate() {
        jdbc = TrackingDb.migrate(PG);
        // 운영(Spring Boot)과 같은 종류의 트랜잭션 관리자. 커밋·롤백 동작을 운영과 맞춘다
        tx = new TransactionTemplate(new JdbcTransactionManager(jdbc.getDataSource()));
    }

    @BeforeEach
    void setUp() {
        TrackingDb.clear(jdbc);
        repository = new JdbcTrackingRepository(jdbc);
    }

    @Test
    void 묶음으로_쓴_상태를_다시_읽으면_넣은_값과_같다() {
        List<EquipmentState> equipments = List.of(equipment("S1-PLC1", EquipState.RUN), idleWithDurations("S2-EQ1"));
        List<EquipmentEvent> events = List.of(new EquipmentEvent("S2-EQ1", EquipState.FAULT, EquipState.IDLE, T0, null));
        List<LineState> lines = List.of(line("BF", 1, 2));
        List<AgvStatus> agvs = List.of(agv("AGV-B01", "N-BF-OUT"), agvWithoutPosition("AGV-B02"));

        writeAll(equipments, events, lines, agvs);

        TrackingSnapshot snapshot = repository.loadAll(); // 재시작 복구가 읽는 그 메서드
        assertThat(snapshot.equipments()).containsExactlyInAnyOrderElementsOf(equipments);
        assertThat(snapshot.equipmentEvents()).containsExactlyElementsOf(events);
        assertThat(snapshot.lines()).containsExactlyElementsOf(lines);
        assertThat(snapshot.agvs()).containsExactlyInAnyOrderElementsOf(agvs); // 위치 null 인 AGV 도 저장된다
    }

    @Test
    void 같은_묶음을_두_번_써도_행_수와_값이_같다() {
        List<EquipmentState> equipments = List.of(equipment("S1-PLC1", EquipState.RUN));
        List<EquipmentEvent> events = List.of(new EquipmentEvent("S1-PLC1", null, EquipState.RUN, T0, null));
        List<LineState> lines = List.of(line("BF", 1, 2));
        List<AgvStatus> agvs = List.of(agv("AGV-B01", "N-BF-OUT"));

        writeAll(equipments, events, lines, agvs);
        writeAll(equipments, events, lines, agvs);

        assertThat(count(jdbc, "equipment_state")).isEqualTo(1);
        assertThat(count(jdbc, "equipment_event")).isEqualTo(1); // 이력은 쌓지만 같은 (설비, 시각, 바뀐 상태)는 한 번
        assertThat(count(jdbc, "line_state")).isEqualTo(1);
        assertThat(count(jdbc, "agv_state")).isEqualTo(1);
        TrackingSnapshot snapshot = repository.loadAll();
        assertThat(snapshot.equipments()).containsExactlyElementsOf(equipments);
        assertThat(snapshot.lines()).containsExactlyElementsOf(lines);
        assertThat(snapshot.agvs()).containsExactlyElementsOf(agvs);
    }

    @Test
    void 한_묶음에_같은_키가_두_번이면_뒤의_값이_남는다() {
        EquipmentState first = equipment("S1-PLC1", EquipState.RUN);
        EquipmentState later = new EquipmentState("S1-PLC1", EquipState.IDLE, null, null,
                T0.plusSeconds(1), T0_RECEIVED.plusSeconds(1), T0_RECEIVED.plusSeconds(1),
                StateDurations.empty().plus(EquipState.RUN, Duration.ofSeconds(1)));

        tx.executeWithoutResult(s -> repository.saveEquipmentStates(List.of(first, later)));

        assertThat(repository.loadAll().equipments()).containsExactly(later);
    }

    @Test
    void 빈_목록이면_예외_없이_아무_행도_생기지_않는다() {
        writeAll(List.of(), List.of(), List.of(), List.of());

        assertThat(count(jdbc, "equipment_state")).isZero();
        assertThat(count(jdbc, "equipment_event")).isZero();
        assertThat(count(jdbc, "line_state")).isZero();
        assertThat(count(jdbc, "agv_state")).isZero();
    }

    /**
     * 확인 필요 항목(계획 PR2 D35): 한 행이 칸 길이를 넘으면 묶음이 어떤 예외로 오는지, SQLState 를 꺼낼 수 있는지,
     * 같은 트랜잭션에서 먼저 쓴 다른 표의 행까지 함께 롤백되는지. last_node_id 는 varchar(40)(V2:139).
     */
    @Test
    void 묶음_안_한_행이_길이를_넘으면_DataIntegrityViolation_22001이고_트랜잭션_전체가_롤백된다() {
        List<AgvStatus> agvs = List.of(agv("AGV-B01", "N-BF-OUT"), agv("AGV-B02", "N".repeat(41)),
                agv("AGV-B03", "N-BF-IN"));

        assertThatThrownBy(() -> tx.executeWithoutResult(s -> {
            repository.saveLineStates(List.of(line("BF", 1, 2))); // 같은 트랜잭션에서 먼저 쓴 다른 표
            repository.saveAgvStates(agvs);
        }))
                .isInstanceOf(DataIntegrityViolationException.class)
                .satisfies(e -> assertThat(sqlStates(e)).contains("22001"));

        assertThat(count(jdbc, "agv_state")).isZero();
        assertThat(count(jdbc, "line_state")).isZero();
    }

    /** CHECK 위반(V2 ck_line_state_occupancy: occupied ≤ capacity)도 같은 종류로 오는지 */
    @Test
    void 묶음_안_한_행이_CHECK를_어기면_DataIntegrityViolation_23514이고_트랜잭션_전체가_롤백된다() {
        List<LineState> lines = List.of(line("BF", 1, 2), line("M1", 3, 2), line("M2", 0, 2));

        assertThatThrownBy(() -> tx.executeWithoutResult(s -> {
            repository.saveEquipmentStates(List.of(equipment("S1-PLC1", EquipState.RUN)));
            repository.saveLineStates(lines);
        }))
                .isInstanceOf(DataIntegrityViolationException.class)
                .satisfies(e -> assertThat(sqlStates(e)).contains("23514"));

        assertThat(count(jdbc, "line_state")).isZero();
        assertThat(count(jdbc, "equipment_state")).isZero();
    }

    /** StateFlusher 가 부르는 순서: 이력 → 설비 → 라인 → AGV, 한 트랜잭션 (계획 PR2 "바뀌는 길") */
    private void writeAll(List<EquipmentState> equipments, List<EquipmentEvent> events, List<LineState> lines,
                          List<AgvStatus> agvs) {
        tx.executeWithoutResult(s -> {
            repository.saveEquipmentEvents(events);
            repository.saveEquipmentStates(equipments);
            repository.saveLineStates(lines);
            repository.saveAgvStates(agvs);
        });
    }

    /** 예외 사슬(cause, SQLException.getNextException)에 든 SQLState 전부. 어디에 실리는지는 드라이버마다 다르다 */
    private static List<String> sqlStates(Throwable e) {
        List<String> states = new ArrayList<>();
        for (Throwable t = e; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (t instanceof SQLException sql) {
                for (SQLException s = sql; s != null; s = s.getNextException()) {
                    if (s.getSQLState() != null) {
                        states.add(s.getSQLState());
                    }
                }
            }
        }
        return states;
    }

    private static EquipmentState equipment(String equipId, EquipState state) {
        return EquipmentState.first(equipId, state, "PV5-261209-0001", null, T0, T0_RECEIVED);
    }

    /** 누적 시간이 든 설비. 0 인 상태는 다시 읽으면 빠지므로 0 보다 큰 값만 넣는다 */
    private static EquipmentState idleWithDurations(String equipId) {
        StateDurations closed = StateDurations.empty()
                .plus(EquipState.RUN, Duration.ofMinutes(30))
                .plus(EquipState.FAULT, Duration.ofMinutes(10));
        return new EquipmentState(equipId, EquipState.IDLE, null, "E-12", T0, T0_RECEIVED, T0_RECEIVED, closed);
    }

    private static LineState line(String zoneId, int occupied, int capacity) {
        return new LineState(zoneId, LineCondition.RUN, occupied, capacity, null, T0, T0_RECEIVED);
    }

    /** 남은 노드·엣지 수는 저장하지 않으므로 null 로 둔다: 다시 읽은 값과 그대로 비교할 수 있다 (D-064) */
    private static AgvStatus agv(String agvId, String lastNodeId) {
        return new AgvStatus(agvId, 12.5, 30.0, 1.57, lastNodeId, true, 82.5, "T-000123",
                List.of(new Load("PV5-261209-0001", "BODY")),
                List.of(new AgvError("ROUTE_BLOCKED", "WARNING", "앞 AGV 대기")),
                null, null, false, 42, T0, T0_RECEIVED);
    }

    /** VDA 5050 에서 위치는 선택 필드: x·y·theta 가 null (V2:136 위치 칸 NULL 허용) */
    private static AgvStatus agvWithoutPosition(String agvId) {
        return new AgvStatus(agvId, null, null, null, null, false, 50.0, null, List.of(), List.of(),
                null, null, true, 7, T0, T0_RECEIVED);
    }
}
