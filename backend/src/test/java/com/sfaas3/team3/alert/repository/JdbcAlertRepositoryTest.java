package com.sfaas3.team3.alert.repository;

import static com.sfaas3.team3.alert.support.AlertFixtures.T0;
import static com.sfaas3.team3.tracking.support.TrackingDb.count;
import static org.assertj.core.api.Assertions.assertThat;

import com.sfaas3.team3.alert.domain.Alert;
import com.sfaas3.team3.alert.domain.AlertEventType;
import com.sfaas3.team3.alert.domain.AlertLevel;
import com.sfaas3.team3.alert.domain.AlertNote;
import com.sfaas3.team3.alert.domain.AlertStatus;
import com.sfaas3.team3.alert.domain.AlertType;
import com.sfaas3.team3.alert.domain.LineStopCause;
import com.sfaas3.team3.alert.domain.MarginCalc;
import com.sfaas3.team3.alert.domain.TargetKind;
import com.sfaas3.team3.alert.domain.WorstMoment;
import com.sfaas3.team3.tracking.support.RequiresDocker;
import com.sfaas3.team3.tracking.support.TrackingDb;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.json.JsonMapper;

/** 경보 저장 (V3__create_alert.sql, decision D-058). 실제 PostgreSQL 17 + 운영과 같은 Flyway 파일 */
@Testcontainers
@RequiresDocker
class JdbcAlertRepositoryTest {

    @Container
    static final PostgreSQLContainer PG = TrackingDb.container();

    private static JdbcTemplate jdbc;
    private JdbcAlertRepository repository;

    @BeforeAll
    static void migrate() {
        jdbc = TrackingDb.migrate(PG);
    }

    @BeforeEach
    void setUp() {
        jdbc.execute("TRUNCATE alert_event, alert RESTART IDENTITY");
        repository = new JdbcAlertRepository(jdbc, JsonMapper.builder().build());
    }

    private static Alert risk() {
        return Alert.open(new Alert.Key(AlertType.LINE_STOP_RISK, TargetKind.ZONE, "BF"), AlertLevel.CRITICAL, -36,
                new MarginCalc(2, 2, 124, 52, 52, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY, 0),
                List.of(new AlertNote(AlertNote.BODY_AGV_SHORTAGE, "쉬는 차체 AGV 없음")),
                List.of(new AlertNote(AlertNote.PRIORITIZE_IDLE_AGV, "유휴 차체 AGV를 BF에 우선 배정")), T0);
    }

    @Test
    void 저장하면_id가_생기고_그대로_읽힌다_원인_계산값_시간대까지() {
        Alert saved = repository.save(risk(), AlertEventType.OPENED, null);

        Alert read = repository.findById(saved.id()).orElseThrow();

        assertThat(read).usingRecursiveComparison().ignoringFields("calc").isEqualTo(saved);
        assertThat(read.calc().etaAgv()).isInfinite(); // 무한대도 그대로 (JSON에는 null로 저장)
        assertThat(read.calc().tFull()).isEqualTo(52);
        assertThat(read.openedAt()).isEqualTo(T0);
    }

    @Test
    void 판단_불가의_모름_표시를_AGV_쪽_셀_쪽_따로_저장하고_읽는다() { // T3-87 4번, T3-93
        double inf = Double.POSITIVE_INFINITY;
        Alert unknown = Alert.open(new Alert.Key(AlertType.LINE_STOP_RISK, TargetKind.ZONE, "BF"), AlertLevel.WARNING,
                null, new MarginCalc(1, 2, 124, 52, 176, inf, 18, inf, false, true),
                List.of(new AlertNote(AlertNote.KIT_SHORTAGE, "결품: S2 키트 0개, 공급 중 5개 · AGV-P01 도착 확인 필요(값 없음)")),
                List.of(), T0);

        Alert read = repository.findById(repository.save(unknown, AlertEventType.OPENED, null).id()).orElseThrow();

        assertThat(read.calc().agvUnknown()).isFalse();
        assertThat(read.calc().cellUnknown()).isTrue();
        assertThat(read.calc().state()).isEqualTo(com.sfaas3.team3.alert.domain.MarginState.UNKNOWN);
        assertThat(read.causes()).extracting(AlertNote::code).containsExactly(AlertNote.KIT_SHORTAGE);
    }

    @Test
    void 결정_원인을_calc에_저장하고_읽는다() { // T3-100, jsonb라 마이그레이션 없음
        double inf = Double.POSITIVE_INFINITY;
        Alert faulted = Alert.open(new Alert.Key(AlertType.LINE_STOP_RISK, TargetKind.ZONE, "BF"),
                AlertLevel.CRITICAL, null, new MarginCalc(1, 2, 124, 52, 176, inf, 18, inf, false, false,
                        LineStopCause.CELL_FAULT),
                List.of(new AlertNote(AlertNote.CELL_FAULT, "BF 맨 앞의 목적 셀을 쓸 수 없음")), List.of(), T0);

        Alert read = repository.findById(repository.save(faulted, AlertEventType.OPENED, null).id()).orElseThrow();

        assertThat(read.calc().primaryCause()).isEqualTo(LineStopCause.CELL_FAULT);
        assertThat(jdbc.queryForObject("SELECT calc->>'primary_cause' FROM alert", String.class))
                .isEqualTo("CELL_FAULT");
    }

    @Test
    void 가장_위험했던_순간을_calc_worst에_저장하고_읽는다_비움_불가는_null() { // T3-100
        List<AlertNote> causes = List.of(new AlertNote(AlertNote.BODY_AGV_SHORTAGE, "쉬는 차체 AGV 없음"));
        WorstMoment numberWorst = new WorstMoment(-36, LineStopCause.AGV_STALLED, causes, T0.plusSeconds(5));
        WorstMoment infWorst = new WorstMoment(null, LineStopCause.AGV_SHORTAGE, causes, T0.plusSeconds(9));
        Alert withNumber = risk();
        withNumber = withNumber.update(withNumber.level(), withNumber.marginS(),
                withNumber.calc().withWorst(numberWorst), withNumber.causes(), withNumber.actions(), T0);

        long id = repository.save(withNumber, AlertEventType.OPENED, null).id();
        WorstMoment readNumber = repository.findById(id).orElseThrow().calc().worst();
        Alert read = repository.findById(id).orElseThrow();
        repository.save(read.update(read.level(), null, read.calc().withWorst(infWorst), read.causes(),
                read.actions(), T0.plusSeconds(9)), null, null);
        WorstMoment readInf = repository.findById(id).orElseThrow().calc().worst();

        assertThat(readNumber).isEqualTo(numberWorst); // 원인 줄·시각까지 그대로
        assertThat(readInf).isEqualTo(infWorst);
        assertThat(jdbc.queryForObject("SELECT calc->'worst'->>'at' FROM alert", String.class))
                .isNotNull();
    }

    @Test
    void worst_키가_없는_예전_행은_null로_읽고_열린_목록_복구에도_worst가_이어진다() {
        WorstMoment w = new WorstMoment(12, LineStopCause.CELL_FULL,
                List.of(new AlertNote(AlertNote.CELL_FULL, "S2 작업 중")), T0);
        Alert open = risk();
        open = open.update(open.level(), open.marginS(), open.calc().withWorst(w), open.causes(), open.actions(), T0);
        long withWorst = repository.save(open, AlertEventType.OPENED, null).id();
        long old = repository.save(Alert.open(new Alert.Key(AlertType.LINE_STOP_RISK, TargetKind.ZONE, "BF2"),
                AlertLevel.WARNING, 10, new MarginCalc(1, 2, 124, 52, 176, 166, 166, 0), List.of(), List.of(), T0),
                AlertEventType.OPENED, null).id();
        jdbc.update("UPDATE alert SET calc = calc - 'worst' WHERE id = ?", old); // T3-100 전 행

        assertThat(repository.findActive()).filteredOn(a -> a.id() == withWorst).singleElement()
                .extracting(a -> a.calc().worst()).isEqualTo(w); // 재시작 복구(findActive) 뒤에도 그대로
        assertThat(repository.findById(old).orElseThrow().calc().worst()).isNull();
    }

    @Test
    void worst나_결정_원인만_바뀐_저장은_alert_event를_늘리지_않는다() { // T3-100 조정 2
        Alert before = repository.save(risk(), AlertEventType.OPENED, null);
        WorstMoment w = new WorstMoment(-50, LineStopCause.AGV_STALLED, before.causes(), T0.plusSeconds(3));
        MarginCalc c = before.calc();
        Alert after = before.update(before.level(), -50, new MarginCalc(c.bfOccupied(), c.bfCapacity(), c.takt(),
                c.tNext(), c.tFull(), c.tClear(), c.etaAgv(), c.etaCell(), c.agvUnknown(), c.cellUnknown(),
                LineStopCause.AGV_STALLED, w), before.causes(), before.actions(), T0.plusSeconds(3));

        repository.save(after, AlertEventType.of(before, after), null); // 서비스와 같은 이력 판단

        assertThat(count(jdbc, "alert_event")).isEqualTo(1); // OPENED만
        assertThat(repository.findById(before.id()).orElseThrow().calc().worst()).isEqualTo(w);
    }

    @Test
    void 기간_안에_열린_정지_위험_경보만_연_순서로_읽는다() { // T3-100 원인 집계
        Alert.Key bf = new Alert.Key(AlertType.LINE_STOP_RISK, TargetKind.ZONE, "BF");
        MarginCalc c = new MarginCalc(1, 2, 124, 52, 176, 120, 18, 120);
        for (long s : List.of(-1L, 0L, 30L, 60L)) { // from 직전, from, 중간, to(제외)
            Alert a = repository.save(Alert.open(bf, AlertLevel.WARNING, (int) s, c, List.of(), List.of(),
                    T0.plusSeconds(s)), AlertEventType.OPENED, null);
            repository.save(a.clear(T0.plusSeconds(s).plusMillis(500)), AlertEventType.CLEARED, null);
        }
        repository.save(Alert.open(new Alert.Key(AlertType.EQUIP_FAULT, TargetKind.EQUIPMENT, "S2-EQ1"),
                AlertLevel.CRITICAL, null, null, List.of(), List.of(), T0.plusSeconds(10)), AlertEventType.OPENED, null);

        List<Alert> found = repository.findLineStopRisksOpenedBetween(T0, T0.plusSeconds(60));

        assertThat(found).extracting(Alert::marginS).containsExactly(0, 30);
        assertThat(found).allMatch(a -> a.type() == AlertType.LINE_STOP_RISK);
    }

    @Test
    void 결정_원인_키가_없는_예전_행은_null로_읽는다() {
        long id = repository.save(risk(), AlertEventType.OPENED, null).id();
        jdbc.update("UPDATE alert SET calc = calc - 'primary_cause' WHERE id = ?", id); // T3-100 전 행

        assertThat(repository.findById(id).orElseThrow().calc().primaryCause()).isNull();
    }

    @Test
    void 진행_없음의_멈춤_시작_시각을_저장하고_읽는다() {
        Alert stall = Alert.open(new Alert.Key(AlertType.AGV_STALLED, TargetKind.AGV, "AGV-B04"), AlertLevel.WARNING,
                List.of(new AlertNote("AGV_STALLED", "AGV-B04 진행 없음")), List.of(), T0, T0.plusSeconds(20));

        Alert read = repository.findById(repository.save(stall, AlertEventType.OPENED, null).id()).orElseThrow();

        assertThat(read.type()).isEqualTo(AlertType.AGV_STALLED);
        assertThat(read.sinceAt()).isEqualTo(T0);
        assertThat(repository.findById(repository.save(risk(), AlertEventType.OPENED, null).id()).orElseThrow()
                .sinceAt()).isNull(); // 다른 종류는 null
    }

    @Test
    void id_없이_같은_경보를_두_번_저장해도_1행이다() {
        repository.save(risk(), AlertEventType.OPENED, null);
        repository.save(risk(), AlertEventType.OPENED, null); // 같은 자연키 → ON CONFLICT

        assertThat(count(jdbc, "alert")).isEqualTo(1);
        assertThat(count(jdbc, "alert_event")).isEqualTo(1);
    }

    @Test
    void 갱신_확인_해제가_같은_행에_쌓이고_이력에_누가_남는다() {
        Alert saved = repository.save(risk(), AlertEventType.OPENED, null);
        Alert acked = repository.save(saved.acknowledge("12345678", T0.plusSeconds(5)), AlertEventType.ACKED,
                "12345678");
        repository.save(acked.clear(T0.plusSeconds(30)), AlertEventType.CLEARED, null);

        Alert read = repository.findById(saved.id()).orElseThrow();
        assertThat(read.status()).isEqualTo(AlertStatus.CLEARED);
        assertThat(read.ackedBy()).isEqualTo("12345678");
        assertThat(count(jdbc, "alert")).isEqualTo(1);
        assertThat(jdbc.queryForList("SELECT actor FROM alert_event ORDER BY id", String.class))
                .containsExactly(null, "12345678", null);
    }

    @Test
    void 열린_것과_최근_목록() {
        Alert open = repository.save(risk(), AlertEventType.OPENED, null);
        Alert fault = repository.save(Alert.open(new Alert.Key(AlertType.EQUIP_FAULT, TargetKind.EQUIPMENT,
                "S2-EQ2"), AlertLevel.CRITICAL, null, null, List.of(), List.of(), T0.plusSeconds(1)),
                AlertEventType.OPENED, null);
        repository.save(fault.clear(T0.plusSeconds(9)), AlertEventType.CLEARED, null);

        assertThat(repository.findActive()).extracting(Alert::id).containsExactly(open.id());
        assertThat(repository.findRecent(null)).extracting(Alert::type)
                .containsExactly(AlertType.EQUIP_FAULT, AlertType.LINE_STOP_RISK); // updated_at 최신순
        assertThat(repository.findRecent(AlertStatus.CLEARED)).extracting(Alert::id).containsExactly(fault.id());
    }
}
