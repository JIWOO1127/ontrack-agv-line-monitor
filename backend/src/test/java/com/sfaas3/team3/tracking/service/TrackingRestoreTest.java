package com.sfaas3.team3.tracking.service;

import static com.sfaas3.team3.tracking.support.TrackingDb.count;
import static org.assertj.core.api.Assertions.assertThat;

import com.sfaas3.team3.tracking.domain.AgvStatus;
import com.sfaas3.team3.tracking.domain.EquipState;
import com.sfaas3.team3.tracking.domain.EquipmentState;
import com.sfaas3.team3.tracking.domain.LineState;
import com.sfaas3.team3.tracking.repository.JdbcTrackingRepository;
import com.sfaas3.team3.tracking.service.HandleResult.Status;
import com.sfaas3.team3.tracking.support.Messages;
import com.sfaas3.team3.tracking.support.Messages.Msg;
import com.sfaas3.team3.tracking.support.MutableClock;
import com.sfaas3.team3.tracking.support.TestMasterData;
import com.sfaas3.team3.tracking.support.TrackingDb;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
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
 * 통합 I3: 서비스를 다시 만들면(서버 재시작) DB의 마지막 상태로 복구한다.
 * 복구 중에는 바깥(WebSocket·경보)으로 알림을 내지 않는다 (decision D-043, D-044).
 */
@Testcontainers
@RequiresDocker
class TrackingRestoreTest {

    private static final String BODY = "PV5-261116-0001";

    @Container
    static final PostgreSQLContainer PG = TrackingDb.container();

    private static JdbcTemplate jdbc;

    private final MutableClock clock = new MutableClock(Instant.parse("2026-11-16T01:00:00Z"));
    private final Messages msg = new Messages(clock);
    private final List<TrackingChange> firstChanges = new ArrayList<>();
    private final List<TrackingChange> restoredChanges = new ArrayList<>();
    private TrackingService first;

    @BeforeAll
    static void migrate() {
        jdbc = TrackingDb.migrate(PG);
    }

    @BeforeEach
    void setUp() {
        TrackingDb.clear(jdbc);
        first = newService(firstChanges);
    }

    @Test
    void 받은_메시지는_바로_DB에_저장된다() {
        accept(first, msg.register(BODY, "CARGO"));
        accept(first, msg.step(BODY, "M1", "ARRIVE"));
        accept(first, msg.equipStatus("S1-PLC1", "RUN"));

        assertThat(count(jdbc, "work_order")).isEqualTo(1);
        assertThat(count(jdbc, "work_order_step")).isEqualTo(1);
        assertThat(count(jdbc, "work_order_event")).isEqualTo(2);
        assertThat(count(jdbc, "equipment_state")).isEqualTo(1);
        assertThat(count(jdbc, "equipment_event")).isEqualTo(1);
    }

    @Test
    void I3_서비스를_다시_만들면_DB의_마지막_상태로_복구한다() {
        playSomeFactory(first);

        clock.advance(Duration.ofMinutes(1)); // 서버가 1분 동안 꺼져 있었다
        TrackingService restored = newService(restoredChanges);
        restored.restore();

        assertThat(restored.vehicle(BODY)).isEqualTo(first.vehicle(BODY)); // 재작업 2회차까지 같다
        assertThat(restored.production()).isEqualTo(first.production());
        assertThat(restored.vehicle(BODY).orElseThrow().reworked()).isTrue();

        EquipmentState equipment = restored.equipment("S1-PLC1").orElseThrow();
        EquipmentState before = first.equipment("S1-PLC1").orElseThrow();
        assertThat(equipment.state()).isEqualTo(EquipState.FAULT);
        assertThat(equipment.alarmCode()).isEqualTo(before.alarmCode());
        assertThat(equipment.stateSince()).isEqualTo(before.stateSince());
        assertThat(equipment.closed()).isEqualTo(before.closed()); // 상태별 누적 시간 (가동률 재료)
        assertThat(restored.equipmentHistory("S1-PLC1")).isEqualTo(first.equipmentHistory("S1-PLC1"));

        LineState line = restored.line("BF").orElseThrow();
        assertThat(line.occupied()).isEqualTo(1);
        assertThat(line.state()).isEqualTo(first.line("BF").orElseThrow().state());
        AgvStatus agv = restored.agv("AGV-B01").orElseThrow();
        assertThat(agv.lastHeaderId()).isEqualTo(first.agv("AGV-B01").orElseThrow().lastHeaderId());
        assertThat(agv.batteryCharge()).isEqualTo(first.agv("AGV-B01").orElseThrow().batteryCharge());
    }

    @Test
    void 복구할_때는_바깥으로_알림을_내지_않고_복구_뒤_메시지는_알린다() {
        playSomeFactory(first);
        assertThat(firstChanges).isNotEmpty(); // 평소에는 바뀔 때마다 알린다

        TrackingService restored = newService(restoredChanges);
        restored.restore();

        assertThat(restoredChanges).isEmpty();
        accept(restored, msg.equipStatus("S1-PLC1", "RUN"));
        assertThat(restoredChanges).containsExactly(new TrackingChange(TrackingChange.Kind.EQUIPMENT, "S1-PLC1"));
    }

    @Test
    void 복구한_뒤_같은_차량_메시지가_다시_오면_중복으로_버린다() {
        Msg register = msg.register(BODY, "CARGO");
        Msg end = msg.step(BODY, "M1", "END");
        accept(first, register);
        accept(first, msg.step(BODY, "M1", "ARRIVE"));
        accept(first, msg.step(BODY, "M1", "START"));
        accept(first, end);

        TrackingService restored = newService(restoredChanges);
        restored.restore();
        // QoS 1 지속 세션은 재시작 뒤 같은 메시지를 다시 보낼 수 있다
        HandleResult again = restored.handle(end.topic(), end.json());

        assertThat(again.status()).isEqualTo(Status.DUPLICATE);
        assertThat(restored.vehicle(BODY)).isEqualTo(first.vehicle(BODY)); // 3회차 END가 새로 생기지 않는다
        assertThat(count(jdbc, "work_order_event")).isEqualTo(4);
    }

    @Test
    void 복구_직후에는_판정_시간이_지나야_통신_끊김으로_본다() {
        accept(first, msg.equipStatus("S1-PLC1", "RUN"));
        clock.advance(Duration.ofMinutes(10)); // 마지막 신호는 10분 전

        TrackingService restored = newService(restoredChanges);
        restored.restore();
        clock.advance(Duration.ofMillis(4_900));
        restored.checkCommLost();
        assertThat(restored.equipment("S1-PLC1").orElseThrow().state()).isEqualTo(EquipState.RUN);

        clock.advance(Duration.ofMillis(100)); // 복구 후 5초 (운영 기준 통신 끊김 판정 시간)
        restored.checkCommLost();
        assertThat(restored.equipment("S1-PLC1").orElseThrow().state()).isEqualTo(EquipState.COMM_LOST);
        assertThat(jdbc.queryForObject("SELECT state FROM equipment_state WHERE equip_id = ?", String.class,
                "S1-PLC1")).isEqualTo("COMM_LOST"); // 끊김 판정도 저장된다
    }

    /** 차량 1대(S2 NG → 재작업 OK), 설비 고장, BF 점유, AGV 상태 */
    private void playSomeFactory(TrackingService service) {
        accept(service, msg.register(BODY, "CARGO"));
        for (String phase : List.of("ARRIVE", "START", "END")) {
            accept(service, msg.step(BODY, "M1", phase));
            clock.advance(Duration.ofSeconds(1));
        }
        accept(service, msg.step(BODY, "S2", "ARRIVE"));
        accept(service, msg.step(BODY, "S2", "START"));
        accept(service, msg.stepWithResult(BODY, "S2", "END", "NG", "NG03"));
        accept(service, msg.step(BODY, "S2", "START")); // 재작업 (ARRIVE 없음, 계약 3.5)
        accept(service, msg.stepWithResult(BODY, "S2", "END", "OK", null));

        accept(service, msg.equipStatus("S1-PLC1", "RUN"));
        clock.advance(Duration.ofSeconds(30));
        accept(service, msg.equipStatus("S1-PLC1", "FAULT").with("alarm_code", "CELL_FAULT"));
        accept(service, msg.lineStatus("BF", "RUN", 1, 2));
        accept(service, msg.agvState("AGV-B01", 7));
    }

    @Test
    void 다음_노드는_DB에_저장하지_않아_복구_뒤에는_모름이다() {
        Msg m = msg.agvState("AGV-B01", 7);
        m.body().putArray("nodeStates").addObject().put("nodeId", "D_BF").put("sequenceId", 2).put("released", true);
        accept(first, m);
        assertThat(first.agv("AGV-B01").orElseThrow().nextNodeId()).isEqualTo("D_BF");

        TrackingService restored = newService(restoredChanges);
        restored.restore();

        // T3-98: remainingNodes 처럼 메모리에만 둔다. 복구 뒤 다음 state 가 오기 전까지는 모름
        assertThat(restored.agv("AGV-B01").orElseThrow().nextNodeId()).isNull();
    }

    private TrackingService newService(List<TrackingChange> changes) {
        return new TrackingService(TestMasterData.basic(), clock, new JdbcTrackingRepository(jdbc),
                List.of(changes::add));
    }

    private static void accept(TrackingService service, Msg m) {
        assertThat(service.handle(m.topic(), m.json()).status()).isEqualTo(Status.ACCEPTED);
    }
}
