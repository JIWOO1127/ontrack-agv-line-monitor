package com.sfaas3.team3.plan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sfaas3.team3.plan.domain.Priority;
import com.sfaas3.team3.plan.domain.PlanLine;
import com.sfaas3.team3.plan.domain.PlanStatus;
import com.sfaas3.team3.plan.domain.StoredPlan;
import com.sfaas3.team3.plan.domain.ValidatedPlan;
import com.sfaas3.team3.plan.dto.PlanListResponse;
import com.sfaas3.team3.plan.repository.JdbcPlanRepository;
import com.sfaas3.team3.plan.repository.PlanRepository;
import com.sfaas3.team3.plan.service.PlanConflictException;
import com.sfaas3.team3.plan.service.PlanQueryService;
import com.sfaas3.team3.plan.service.PlanSaveResult;
import com.sfaas3.team3.plan.service.PlanStoreService;
import com.sfaas3.team3.tracking.support.RequiresDocker;
import com.sfaas3.team3.tracking.support.TrackingDb;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.Connection;
import java.time.Instant;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.FileSystemResource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * 투입 계획 저장·목록 — 일회용 PostgreSQL 17(Testcontainers) + 운영 마이그레이션(V1·V2) + V4 변경안(docs/design/plan-schema.sql).
 * 서비스는 스프링 컨텍스트의 @Transactional 프록시를 거쳐 부른다(롤백·동시성 확인).
 * Docker가 없는 PC에서는 건너뛰고, CI에서는 항상 돈다(@RequiresDocker).
 */
@Testcontainers
@RequiresDocker
class PlanStorePostgresTest {

    static final Path V4_PROPOSAL = Path.of("../docs/design/plan-schema.sql");

    @Container
    static final PostgreSQLContainer PG = TrackingDb.container();

    static JdbcTemplate jdbc;
    static DataSource dataSource;
    static AnnotationConfigApplicationContext ctx;
    static long operatorId;

    @BeforeAll
    static void migrate() throws Exception {
        jdbc = TrackingDb.migrate(PG);
        dataSource = jdbc.getDataSource();
        try (Connection c = dataSource.getConnection()) {
            ScriptUtils.executeSqlScript(c, new FileSystemResource(V4_PROPOSAL));
        }
        operatorId = jdbc.queryForObject(
                "INSERT INTO users (employee_no, password_hash, name, role) VALUES ('00000101', 'x', '관제', 'OPERATOR') "
                        + "RETURNING id", Long.class);
        ctx = startApp(JdbcPlanRepository::new);
    }

    @AfterAll
    static void stop() {
        if (ctx != null) {
            ctx.close();
        }
    }

    @BeforeEach
    void clear() {
        jdbc.execute("TRUNCATE production_plan_item, production_plan RESTART IDENTITY");
    }

    /** 앱 한 번에 해당한다. 저장소만 바꿔 끼울 수 있다(실패·경쟁 주입). */
    static AnnotationConfigApplicationContext startApp(java.util.function.Function<JdbcTemplate, PlanRepository> repo) {
        var app = new AnnotationConfigApplicationContext();
        app.register(TxConfig.class);
        app.registerBean(JdbcTemplate.class, () -> new JdbcTemplate(dataSource));
        app.registerBean(PlanRepository.class, () -> repo.apply(app.getBean(JdbcTemplate.class)));
        app.registerBean(PlanStoreService.class);
        app.registerBean(PlanQueryService.class);
        app.refresh();
        return app;
    }

    static PlanStoreService store() {
        return ctx.getBean(PlanStoreService.class);
    }

    static PlanQueryService query() {
        return ctx.getBean(PlanQueryService.class);
    }

    // ───────── 픽스처 ─────────

    static final String PLAN = "PLAN-261116-01";

    /** plans.md §2.5 예시 파일 */
    static byte[] csv(String planId, String extra) {
        return ("plan_id,seq,spec,qty,planned_start,priority,note\n"
                + planId + ",1,CARGO,6,09:00:00,보통,\n"
                + planId + ",2,CHASSIS,1,09:26:00,긴급,샤시캡은 셀 없이 BF → Q1\n"
                + extra).getBytes(StandardCharsets.UTF_8);
    }

    static ValidatedPlan plan(String planId) {
        return new ValidatedPlan(planId, List.of(
                new PlanLine(2, 1, "CARGO", 6, LocalTime.of(9, 0), Priority.NORMAL, null),
                new PlanLine(3, 2, "CHASSIS", 1, LocalTime.of(9, 26), Priority.URGENT, "샤시캡은 셀 없이 BF → Q1")));
    }

    static int count(String table) {
        return TrackingDb.count(jdbc, table);
    }

    // ───────── 정상 저장 ─────────

    @Test
    void 검증된_계획과_모든_행을_저장하고_최초_업로드_시각을_남긴다() {
        Instant before = Instant.now().minusSeconds(5);

        PlanSaveResult result = store().save(csv(PLAN, ""), plan(PLAN), operatorId);

        assertThat(result.duplicate()).isFalse();
        StoredPlan saved = result.plan();
        assertThat(saved.planId()).isEqualTo(PLAN);
        assertThat(saved.version()).isEqualTo(1);
        assertThat(saved.status()).isEqualTo(PlanStatus.VALIDATED);
        assertThat(saved.rowCount()).isEqualTo(2);
        assertThat(saved.totalQty()).isEqualTo(7);
        assertThat(saved.fileHash()).hasSize(64).matches("[0-9a-f]{64}");
        assertThat(saved.createdAt()).isAfter(before).isBefore(Instant.now().plusSeconds(5));
        assertThat(saved.releasedAt()).isNull();

        assertThat(count("production_plan")).isEqualTo(1);
        assertThat(count("production_plan_item")).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT created_by FROM production_plan", Long.class)).isEqualTo(operatorId);
        assertThat(jdbc.queryForObject(
                "SELECT data_type FROM information_schema.columns WHERE table_name = 'production_plan' "
                        + "AND column_name = 'created_at'", String.class)).isEqualTo("timestamp with time zone");
    }

    @Test
    void 발행_서비스는_행을_seq_오름차순으로_모든_값과_함께_읽는다() {
        // 파일 순서와 seq 순서가 달라도 seq 순으로 읽는다
        ValidatedPlan shuffled = new ValidatedPlan(PLAN, List.of(
                new PlanLine(2, 10, "WAV", 1, null, Priority.URGENT, null),
                new PlanLine(3, 2, "PASSENGER", 2, LocalTime.of(23, 59, 59), Priority.NORMAL, "메모"),
                new PlanLine(4, 5, "CARGO", 4, LocalTime.MIDNIGHT, Priority.NORMAL, null)));
        store().save(csv(PLAN, "x\n"), shuffled, operatorId);

        PlanRepository repository = ctx.getBean(PlanRepository.class);
        assertThat(repository.findRows(PLAN)).containsExactly(
                new PlanLine(3, 2, "PASSENGER", 2, LocalTime.of(23, 59, 59), Priority.NORMAL, "메모"),
                new PlanLine(4, 5, "CARGO", 4, LocalTime.MIDNIGHT, Priority.NORMAL, null),
                new PlanLine(2, 10, "WAV", 1, null, Priority.URGENT, null));
        assertThat(repository.findByPlanId(PLAN)).map(StoredPlan::totalQty).contains(7L);
        assertThat(repository.findByPlanId("NO-SUCH")).isEmpty();
        assertThat(repository.findRows("NO-SUCH")).isEmpty();
    }

    @Test
    void 올린_사람을_모르면_created_by는_비워_둔다() {
        store().save(csv(PLAN, ""), plan(PLAN), null);

        assertThat(jdbc.queryForObject("SELECT created_by FROM production_plan", Long.class)).isNull();
    }

    // ───────── 같은 파일 두 번 ─────────

    @Test
    void 같은_파일을_다시_올리면_기존_계획을_duplicate로_돌려주고_최초_업로드_시각을_유지한다() {
        PlanSaveResult first = store().save(csv(PLAN, ""), plan(PLAN), operatorId);

        PlanSaveResult again = store().save(csv(PLAN, ""), plan(PLAN), operatorId);

        assertThat(again.duplicate()).isTrue();
        assertThat(again.plan()).isEqualTo(first.plan());
        assertThat(again.plan().createdAt()).isEqualTo(first.plan().createdAt());
        assertThat(count("production_plan")).isEqualTo(1);
        assertThat(count("production_plan_item")).isEqualTo(2);
    }

    @Test
    void 발행한_뒤에_같은_파일을_올려도_오류가_아니라_발행된_계획을_돌려준다() {
        store().save(csv(PLAN, ""), plan(PLAN), operatorId);
        jdbc.update("UPDATE production_plan SET status = 'RELEASED', released_at = now() WHERE plan_id = ?", PLAN);

        PlanSaveResult again = store().save(csv(PLAN, ""), plan(PLAN), operatorId);

        assertThat(again.duplicate()).isTrue();
        assertThat(again.plan().status()).isEqualTo(PlanStatus.RELEASED);
        assertThat(again.plan().releasedAt()).isNotNull();
    }

    @Test
    void 같은_파일을_동시에_두_번_올려도_계획과_행은_한_세트만_저장된다() throws Exception {
        // 두 요청이 모두 INSERT 직전까지 온 뒤에 동시에 넣는다 → 조회 후 삽입 경쟁을 DB UNIQUE가 막는지 본다
        CyclicBarrier bothReady = new CyclicBarrier(2);
        try (var app = startApp(j -> new BarrierPlanRepository(j, bothReady))) {
            PlanStoreService racing = app.getBean(PlanStoreService.class);
            List<PlanSaveResult> results = runTogether(
                    () -> racing.save(csv(PLAN, ""), plan(PLAN), operatorId),
                    () -> racing.save(csv(PLAN, ""), plan(PLAN), operatorId));

            assertThat(results).extracting(PlanSaveResult::duplicate).containsExactlyInAnyOrder(false, true);
            assertThat(results.get(0).plan()).isEqualTo(results.get(1).plan());
        }
        assertThat(count("production_plan")).isEqualTo(1);
        assertThat(count("production_plan_item")).isEqualTo(2);
    }

    // ───────── 같은 plan_id, 다른 파일 ─────────

    @Test
    void 같은_plan_id에_다른_파일을_올리면_충돌이고_기존_계획은_그대로다() {
        PlanSaveResult first = store().save(csv(PLAN, ""), plan(PLAN), operatorId);

        // 줄 끝만 달라도 다른 파일이다 (바이트 해시)
        byte[] crlf = new String(csv(PLAN, ""), StandardCharsets.UTF_8).replace("\n", "\r\n")
                .getBytes(StandardCharsets.UTF_8);
        assertThatThrownBy(() -> store().save(crlf, plan(PLAN), operatorId))
                .isInstanceOf(PlanConflictException.class)
                .hasMessageContaining(PLAN)
                .satisfies(e -> assertThat(((PlanConflictException) e).planId()).isEqualTo(PLAN));

        assertThat(count("production_plan")).isEqualTo(1);
        assertThat(count("production_plan_item")).isEqualTo(2);
        assertThat(ctx.getBean(PlanRepository.class).findByPlanId(PLAN)).contains(first.plan());
    }

    @Test
    void 같은_plan_id의_다른_파일이_동시에_오면_하나만_저장되고_다른_하나는_충돌이다() throws Exception {
        CyclicBarrier bothReady = new CyclicBarrier(2);
        try (var app = startApp(j -> new BarrierPlanRepository(j, bothReady))) {
            PlanStoreService racing = app.getBean(PlanStoreService.class);
            List<Object> results = runTogetherCatching(
                    () -> racing.save(csv(PLAN, ""), plan(PLAN), operatorId),
                    () -> racing.save(csv(PLAN, "\n"), plan(PLAN), operatorId));

            assertThat(results).filteredOn(r -> r instanceof PlanSaveResult).hasSize(1);
            assertThat(results).filteredOn(r -> r instanceof PlanConflictException).hasSize(1);
        }
        assertThat(count("production_plan")).isEqualTo(1);
        assertThat(count("production_plan_item")).isEqualTo(2);
    }

    // ───────── 행 저장 실패 → 전체 롤백 ─────────

    @Test
    void 행_저장이_DB에서_실패하면_계획도_롤백된다() {
        // 검증기를 우회한 seq 중복 → UNIQUE (plan_id, seq) 위반이 행 INSERT에서 난다
        ValidatedPlan badRows = new ValidatedPlan(PLAN, List.of(
                new PlanLine(2, 1, "CARGO", 1, null, Priority.NORMAL, null),
                new PlanLine(3, 1, "WAV", 1, null, Priority.NORMAL, null)));

        assertThatThrownBy(() -> store().save(csv(PLAN, ""), badRows, operatorId))
                .isInstanceOf(DataIntegrityViolationException.class);

        assertThat(count("production_plan")).isZero();
        assertThat(count("production_plan_item")).isZero();
        // 해시·plan_id가 남지 않았으므로 같은 파일을 바로 다시 올릴 수 있다
        assertThat(store().save(csv(PLAN, ""), plan(PLAN), operatorId).duplicate()).isFalse();
    }

    @Test
    void 행_저장_중_예외가_나면_계획도_롤백된다() {
        try (var app = startApp(FailingRowsRepository::new)) {
            assertThatThrownBy(() -> app.getBean(PlanStoreService.class).save(csv(PLAN, ""), plan(PLAN), operatorId))
                    .isInstanceOf(IllegalStateException.class);
        }
        assertThat(count("production_plan")).isZero();
        assertThat(count("production_plan_item")).isZero();
    }

    // ───────── 빈 값 ─────────

    @Test
    void 빈_파일이나_행_없는_계획은_저장하지_않는다() {
        assertThatThrownBy(() -> store().save(new byte[0], plan(PLAN), operatorId))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store().save(null, plan(PLAN), operatorId))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store().save(csv(PLAN, ""), new ValidatedPlan(PLAN, List.of()), operatorId))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store().save(csv(PLAN, ""), null, operatorId))
                .isInstanceOf(IllegalArgumentException.class);

        assertThat(count("production_plan")).isZero();
    }

    // ───────── 목록 ─────────

    @Test
    void 계획이_없으면_빈_목록과_total_0() {
        PlanListResponse list = query().list();

        assertThat(list.items()).isEmpty();
        assertThat(list.total()).isZero();
    }

    @Test
    void 목록은_최근_업로드가_위이고_바깥_total은_계획_건수_항목_total은_qty_합계다() {
        store().save(csv("PLAN-A", ""), plan("PLAN-A"), operatorId);
        store().save(csv("PLAN-B", ""), new ValidatedPlan("PLAN-B", List.of(
                new PlanLine(2, 1, "WAV", 3, null, Priority.NORMAL, null))), operatorId);
        store().save(csv("PLAN-C", ""), plan("PLAN-C"), operatorId);
        // 업로드 시각을 고정해 순서를 확실히 한다. B와 C는 같은 시각 → 나중에 넣은 C가 위
        jdbc.update("UPDATE production_plan SET created_at = '2026-11-16T08:00:00Z' WHERE plan_id = 'PLAN-A'");
        jdbc.update("UPDATE production_plan SET created_at = '2026-11-16T07:00:00Z' WHERE plan_id IN ('PLAN-B','PLAN-C')");
        jdbc.update("UPDATE production_plan SET status = 'RELEASED', released_at = '2026-11-16T08:30:00Z' "
                + "WHERE plan_id = 'PLAN-A'");

        PlanListResponse list = query().list();

        assertThat(list.total()).isEqualTo(3);
        assertThat(list.items()).extracting(p -> p.planId()).containsExactly("PLAN-A", "PLAN-C", "PLAN-B");
        var a = list.items().get(0);
        assertThat(a.status()).isEqualTo("RELEASED");
        assertThat(a.rowCount()).isEqualTo(2);
        assertThat(a.total()).isEqualTo(7);
        assertThat(a.createdAt()).hasToString("2026-11-16T17:00+09:00");
        assertThat(a.releasedAt()).hasToString("2026-11-16T17:30+09:00");
        var b = list.items().get(2);
        assertThat(b.status()).isEqualTo("VALIDATED");
        assertThat(b.rowCount()).isEqualTo(1);
        assertThat(b.total()).isEqualTo(3);
        assertThat(b.releasedAt()).isNull();
    }

    // ───────── 도우미 ─────────

    @SafeVarargs
    static <T> List<T> runTogether(Callable<T>... tasks) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(tasks.length);
        try {
            List<Future<T>> futures = new ArrayList<>();
            for (Callable<T> t : tasks) {
                futures.add(pool.submit(t));
            }
            List<T> results = new ArrayList<>();
            for (Future<T> f : futures) {
                results.add(f.get(30, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }

    @SafeVarargs
    static List<Object> runTogetherCatching(Callable<?>... tasks) throws Exception {
        List<Callable<Object>> wrapped = new ArrayList<>();
        for (Callable<?> t : tasks) {
            wrapped.add(() -> {
                try {
                    return t.call();
                } catch (RuntimeException e) {
                    return e;
                }
            });
        }
        @SuppressWarnings("unchecked")
        Callable<Object>[] array = wrapped.toArray(new Callable[0]);
        return runTogether(array);
    }

    @Configuration
    @EnableTransactionManagement
    static class TxConfig {
        @Bean
        PlatformTransactionManager transactionManager() {
            return new DataSourceTransactionManager(dataSource);
        }
    }

    /** 두 요청이 모두 계획 INSERT 직전에 도착할 때까지 기다린다. */
    static class BarrierPlanRepository extends JdbcPlanRepository {
        private final CyclicBarrier barrier;

        BarrierPlanRepository(JdbcTemplate jdbc, CyclicBarrier barrier) {
            super(jdbc);
            this.barrier = barrier;
        }

        @Override
        public Optional<Long> insertPlanIfAbsent(String planId, String fileHash, Long createdBy) {
            try {
                barrier.await(10, TimeUnit.SECONDS);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
            return super.insertPlanIfAbsent(planId, fileHash, createdBy);
        }
    }

    /** 계획은 실제로 넣고, 행을 넣을 때 실패한다. */
    static class FailingRowsRepository extends JdbcPlanRepository {
        FailingRowsRepository(JdbcTemplate jdbc) {
            super(jdbc);
        }

        @Override
        public void insertRows(String planId, List<PlanLine> rows) {
            super.insertRows(planId, rows.subList(0, 1));
            throw new IllegalStateException("행 저장 실패 주입");
        }
    }
}
