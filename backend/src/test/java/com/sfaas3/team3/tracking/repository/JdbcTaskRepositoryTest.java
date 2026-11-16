package com.sfaas3.team3.tracking.repository;

import static com.sfaas3.team3.tracking.support.TrackingDb.count;
import static org.assertj.core.api.Assertions.assertThat;

import com.sfaas3.team3.tracking.domain.FmsTask;
import com.sfaas3.team3.tracking.domain.TaskAssignment;
import com.sfaas3.team3.tracking.service.HandleResult.Status;
import com.sfaas3.team3.tracking.service.TrackingChange;
import com.sfaas3.team3.tracking.service.TrackingService;
import com.sfaas3.team3.tracking.support.Messages;
import com.sfaas3.team3.tracking.support.Messages.Msg;
import com.sfaas3.team3.tracking.support.MutableClock;
import com.sfaas3.team3.tracking.support.RequiresDocker;
import com.sfaas3.team3.tracking.support.TestMasterData;
import com.sfaas3.team3.tracking.support.TrackingDb;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * FMS task 저장·복구 (V5__create_fms_task.sql, T3-26 decision D-068) — 실제 PostgreSQL 17 + 운영 마이그레이션.
 * Docker가 없는 PC에서는 건너뛰고, CI에서는 항상 돈다(@RequiresDocker, decision D-048).
 */
@Testcontainers
@RequiresDocker
class JdbcTaskRepositoryTest {

    private static final String TASK = "PLAN-261116-01-1-1-L1";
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

    // ---- 저장 ----

    @Test
    void 같은_task를_두_번_저장해도_현재_1줄_이력_1줄() {
        FmsTask task = task(TASK, "ASSIGNED", 2, T0);

        repository.saveTask(task, "msg-1", null);
        repository.saveTask(task, "msg-1", null);

        assertThat(count(jdbc, "fms_task")).isEqualTo(1);
        assertThat(count(jdbc, "fms_task_event")).isEqualTo(1);
    }

    @Test
    void 새_revision은_현재_상태를_바꾸고_이력에_이전_상태와_함께_쌓인다() {
        repository.saveTask(task(TASK, "ASSIGNED", 2, T0), "msg-1", null);
        repository.saveTask(task(TASK, "TO_PICKUP", 3, T0.plusSeconds(5)), "msg-2", "ASSIGNED");

        assertThat(jdbc.queryForObject("SELECT status FROM fms_task WHERE task_id = ?", String.class, TASK))
                .isEqualTo("TO_PICKUP");
        assertThat(jdbc.queryForList(
                "SELECT coalesce(prev_status, '-') || '>' || status FROM fms_task_event ORDER BY revision",
                String.class)).containsExactly("->ASSIGNED", "ASSIGNED>TO_PICKUP");
    }

    @Test
    void 옛_revision을_저장해도_DB의_현재_상태는_되돌아가지_않는다() {
        repository.saveTask(task(TASK, "TO_DROPOFF", 5, T0), "msg-5", "LOADING");
        repository.saveTask(task(TASK, "TO_PICKUP", 3, T0.minusSeconds(10)), "msg-3", "ASSIGNED");

        assertThat(jdbc.queryForObject("SELECT status FROM fms_task WHERE task_id = ?", String.class, TASK))
                .isEqualTo("TO_DROPOFF");
        assertThat(jdbc.queryForObject("SELECT revision FROM fms_task WHERE task_id = ?", Long.class, TASK))
                .isEqualTo(5L);
    }

    @Test
    void 배정은_task보다_먼저_와도_저장되고_같은_배정_두_번은_1줄() {
        TaskAssignment a = new TaskAssignment("asg-1", TASK, "AGV-B01", null, "NEAREST", "가까움", T0, T0_RECEIVED);

        repository.saveAssignment(a);
        repository.saveAssignment(a);

        assertThat(count(jdbc, "fms_task")).isZero();
        assertThat(count(jdbc, "fms_task_assignment")).isEqualTo(1);
    }

    @Test
    void 시각은_timestamptz로_같은_순간이_그대로_돌아온다() {
        FmsTask saved = task(TASK, "ASSIGNED", 2, T0);
        repository.saveTask(saved, "msg-1", null);

        FmsTask loaded = repository.loadTasks(T0.minusSeconds(1)).tasks().getFirst();

        assertThat(loaded).isEqualTo(saved); // 모든 필드(null 칸 포함)와 ts·received_at이 같다
        assertThat(jdbc.queryForObject(
                "SELECT data_type FROM information_schema.columns WHERE table_name = 'fms_task' AND column_name = 'ts'",
                String.class)).isEqualTo("timestamp with time zone");
    }

    // ---- 복구 범위 ----

    @Test
    void 복구는_진행_중_task_전부와_기준_뒤에_끝난_task_그리고_task마다_마지막_배정() {
        Instant cut = T0.plusSeconds(60);
        repository.saveTask(task("A-L1", "TO_PICKUP", 3, T0), "a", null);          // 진행 중: 오래돼도 복구
        repository.saveTask(task("B-L1", "COMPLETED", 7, T0), "b", "UNLOADING");   // 기준 전에 끝남: 빼기
        repository.saveTask(task("C-L1", "CANCELLED", 2, cut.plusSeconds(1)), "c", "ASSIGNED"); // 기준 뒤: 복구
        repository.saveAssignment(new TaskAssignment("a1", "A-L1", "AGV-B01", null, "NEAREST", null, T0, T0));
        repository.saveAssignment(new TaskAssignment("a2", "A-L1", "AGV-B02", "AGV-B01", "MANUAL", null,
                T0.plusSeconds(5), T0.plusSeconds(5)));                                // A의 마지막 배정
        repository.saveAssignment(new TaskAssignment("b1", "B-L1", "AGV-B03", null, "NEAREST", null, T0, T0));
        repository.saveAssignment(new TaskAssignment("o1", "ORPHAN-NEW", "AGV-B04", null, "NEAREST", null,
                cut.plusSeconds(2), cut.plusSeconds(2)));                              // task보다 먼저 온 최근 배정
        repository.saveAssignment(new TaskAssignment("o2", "ORPHAN-OLD", "AGV-B04", null, "NEAREST", null, T0, T0));

        TaskSnapshot snapshot = repository.loadTasks(cut);

        assertThat(snapshot.tasks()).extracting(FmsTask::taskId).containsExactlyInAnyOrder("A-L1", "C-L1");
        assertThat(snapshot.assignments()).extracting(TaskAssignment::msgId).containsExactlyInAnyOrder("a2", "o1");
    }

    // ---- 재시작 끝까지 ----

    @Test
    void 재시작하면_DB로_task와_배정을_복구하고_알리지_않으며_옛_메시지는_다시_반영하지_않는다() {
        MutableClock clock = new MutableClock(T0);
        Messages msg = new Messages(clock);
        TrackingService before = new TrackingService(TestMasterData.basic(), clock, repository, List.of());
        Msg assignment = msg.fmsAssignment(TASK, "AGV-B01");
        Msg oldTask = msg.fmsTask(TASK, "ASSIGNED", 2);
        assertThat(handle(before, assignment)).isEqualTo(Status.ACCEPTED);
        assertThat(handle(before, oldTask)).isEqualTo(Status.ACCEPTED);
        assertThat(handle(before, msg.fmsTask(TASK, "TO_PICKUP", 3))).isEqualTo(Status.ACCEPTED);

        clock.advance(Duration.ofMinutes(1));
        List<TrackingChange> changes = new ArrayList<>();
        TrackingService after = new TrackingService(TestMasterData.basic(), clock, repository,
                List.of(changes::add));
        after.restore();

        assertThat(after.task(TASK).orElseThrow().status()).isEqualTo("TO_PICKUP");
        assertThat(after.task(TASK)).isEqualTo(before.task(TASK));
        assertThat(after.taskAssignment(TASK)).isEqualTo(before.taskAssignment(TASK));
        assertThat(changes).isEmpty(); // 복구 중에는 보내지 않는다 (D-044)
        // 브로커가 지속 세션으로 다시 보낸 메시지: task는 revision이, 배정은 복구한 msg_id가 막는다
        assertThat(handle(after, oldTask)).isEqualTo(Status.STALE);
        assertThat(handle(after, assignment)).isEqualTo(Status.DUPLICATE);
        assertThat(changes).isEmpty();
        assertThat(count(jdbc, "fms_task_event")).isEqualTo(2);
    }

    private static Status handle(TrackingService service, Msg m) {
        return service.handle(m.topic(), m.json()).status();
    }

    private static FmsTask task(String taskId, String status, long revision, Instant ts) {
        return new FmsTask(taskId, "BODY_TRANSFER", status, "PV5-261116-0001", "PLAN-261116-01", 1, "CARGO", 1,
                "ST-BF-OUT", null, "AGV-B01", 48, null, revision, ts, ts.plusMillis(80));
    }
}
