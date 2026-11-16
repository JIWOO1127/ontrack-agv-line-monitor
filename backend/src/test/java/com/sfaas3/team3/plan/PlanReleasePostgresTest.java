package com.sfaas3.team3.plan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sfaas3.team3.common.exception.BusinessException;
import com.sfaas3.team3.common.exception.ErrorCode;
import com.sfaas3.team3.plan.domain.PlanLine;
import com.sfaas3.team3.plan.domain.PlanStatus;
import com.sfaas3.team3.plan.domain.Priority;
import com.sfaas3.team3.plan.domain.ValidatedPlan;
import com.sfaas3.team3.plan.dto.PlanResponse;
import com.sfaas3.team3.plan.mqtt.MessagePublisher;
import com.sfaas3.team3.plan.mqtt.PublishException;
import com.sfaas3.team3.plan.repository.JdbcPlanRepository;
import com.sfaas3.team3.plan.repository.PlanRepository;
import com.sfaas3.team3.plan.service.PlanAlreadyReleasedException;
import com.sfaas3.team3.plan.service.PlanPublishFailedException;
import com.sfaas3.team3.plan.service.PlanReleaseService;
import com.sfaas3.team3.plan.service.PlanStoreService;
import com.sfaas3.team3.plan.support.FakeMessagePublisher;
import com.sfaas3.team3.tracking.support.MutableClock;
import com.sfaas3.team3.tracking.support.RequiresDocker;
import com.sfaas3.team3.tracking.support.TrackingDb;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.Connection;
import java.time.Instant;
import java.time.LocalTime;
import java.util.List;
import java.util.concurrent.CountDownLatch;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 투입 계획 발행 (POST /api/plans/{plan_id}/releases의 서비스) — 실제 PostgreSQL 17 + V4 변경안 + 가짜 MQTT 발행기.
 * 서비스는 @Transactional 프록시를 거쳐 부른다(실패 시 롤백, 동시 발행 확인).
 */
@Testcontainers
@RequiresDocker
class PlanReleasePostgresTest {

    static final String PLAN = "PLAN-261116-01";
    static final String TOPIC = "ontrack/v1/plan/released";
    /** 업로드: 2026-11-16 00:30 KST (UTC로는 11-15). 날짜를 UTC로 잘못 잡으면 11-15가 나온다 */
    static final String UPLOADED_UTC = "2026-11-15T15:30:00Z";
    /** 발행: 다음 날 2026-11-17 10:00:00.123 KST */
    static final Instant RELEASE_AT = Instant.parse("2026-11-17T01:00:00.123Z");

    @Container
    static final PostgreSQLContainer PG = TrackingDb.container();

    static JdbcTemplate jdbc;
    static DataSource dataSource;

    final JsonMapper json = JsonMapper.builder().build();
    FakeMessagePublisher publisher;
    MutableClock clock;
    AnnotationConfigApplicationContext ctx;

    @BeforeAll
    static void migrate() throws Exception {
        jdbc = TrackingDb.migrate(PG);
        dataSource = jdbc.getDataSource();
        try (Connection c = dataSource.getConnection()) {
            ScriptUtils.executeSqlScript(c, new FileSystemResource(Path.of("../docs/design/plan-schema.sql")));
        }
    }

    @BeforeEach
    void setUp() {
        jdbc.execute("TRUNCATE production_plan_item, production_plan RESTART IDENTITY");
        publisher = new FakeMessagePublisher();
        clock = new MutableClock(RELEASE_AT);
        ctx = new AnnotationConfigApplicationContext();
        ctx.register(TxConfig.class);
        ctx.registerBean(JdbcTemplate.class, () -> new JdbcTemplate(dataSource));
        ctx.registerBean(PlanRepository.class, () -> new JdbcPlanRepository(ctx.getBean(JdbcTemplate.class)));
        ctx.registerBean(MessagePublisher.class, () -> publisher);
        ctx.registerBean(PlanStoreService.class);
        ctx.registerBean(PlanReleaseService.class,
                () -> new PlanReleaseService(ctx.getBean(PlanRepository.class), publisher, clock));
        ctx.refresh();
    }

    @org.junit.jupiter.api.AfterEach
    void tearDown() {
        ctx.close();
    }

    @AfterAll
    static void none() {
    }

    PlanReleaseService release() {
        return ctx.getBean(PlanReleaseService.class);
    }

    /** 파일 순서는 seq 3, 1, 2. 2는 시각 빈 값·긴급 */
    void uploadPlan() {
        ValidatedPlan plan = new ValidatedPlan(PLAN, List.of(
                new PlanLine(2, 3, "CARGO", 4, LocalTime.of(9, 16), Priority.NORMAL, null),
                new PlanLine(3, 1, "CARGO", 6, LocalTime.of(9, 0), Priority.NORMAL, "메모는 안 나감"),
                new PlanLine(4, 2, "CHASSIS", 1, null, Priority.URGENT, null)));
        ctx.getBean(PlanStoreService.class).save(("file " + PLAN).getBytes(StandardCharsets.UTF_8), plan, null);
        jdbc.update("UPDATE production_plan SET created_at = ?::timestamptz WHERE plan_id = ?", UPLOADED_UTC, PLAN);
    }

    String status() {
        return jdbc.queryForObject("SELECT status FROM production_plan WHERE plan_id = ?", String.class, PLAN);
    }

    Instant releasedAt() {
        java.sql.Timestamp t = jdbc.queryForObject("SELECT released_at FROM production_plan WHERE plan_id = ?",
                java.sql.Timestamp.class, PLAN);
        return t == null ? null : t.toInstant();
    }

    // ───────── 정상 발행 ─────────

    @Test
    void 발행하면_retained_QoS1로_계약_모양의_JSON을_보내고_RELEASED가_된다() {
        uploadPlan();

        PlanResponse res = release().release(PLAN, 7L);

        assertThat(publisher.acked).hasSize(1);
        FakeMessagePublisher.Sent sent = publisher.acked.getFirst();
        assertThat(sent.topic()).isEqualTo(TOPIC);
        assertThat(sent.qos()).isEqualTo(1);
        assertThat(sent.retained()).isTrue();

        String msgId = json.readTree(sent.payload()).get("msg_id").asString();
        assertThat(msgId).matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
        // 전체 JSON: 필드 순서, seq 오름차순, 업로드 KST 날짜(11-16) + CSV 시각, null 시각, 숫자 우선순위, note 없음
        assertThat(sent.payload()).isEqualTo("{\"msg_id\":\"" + msgId + "\",\"ts\":\"2026-11-17T10:00:00.123+09:00\","
                + "\"plan_id\":\"PLAN-261116-01\",\"version\":1,\"items\":["
                + "{\"seq\":1,\"spec\":\"CARGO\",\"qty\":6,\"planned_start\":\"2026-11-16T09:00:00+09:00\",\"priority\":0},"
                + "{\"seq\":2,\"spec\":\"CHASSIS\",\"qty\":1,\"planned_start\":null,\"priority\":1},"
                + "{\"seq\":3,\"spec\":\"CARGO\",\"qty\":4,\"planned_start\":\"2026-11-16T09:16:00+09:00\",\"priority\":0}"
                + "]}");

        assertThat(status()).isEqualTo("RELEASED");
        assertThat(releasedAt()).isEqualTo(RELEASE_AT);
        assertThat(res.status()).isEqualTo(PlanStatus.RELEASED.name());
        assertThat(res.planId()).isEqualTo(PLAN);
        assertThat(res.rowCount()).isEqualTo(3);
        assertThat(res.total()).isEqualTo(11);
        assertThat(res.releasedAt()).hasToString("2026-11-17T10:00:00.123+09:00");
    }

    @Test
    void 우선순위는_JSON_숫자이고_시각이_빈_행은_JSON_null이다() {
        uploadPlan();
        release().release(PLAN, null);

        JsonNode items = json.readTree(publisher.acked.getFirst().payload()).get("items");
        assertThat(items.get(0).get("priority").isInt()).isTrue();
        assertThat(items.get(1).get("priority").asInt()).isEqualTo(1);
        assertThat(items.get(1).get("planned_start").isNull()).isTrue();
        assertThat(items.get(1).has("note")).isFalse();
    }

    // ───────── 오류 ─────────

    @Test
    void 이미_발행한_계획은_409이고_다시_보내지_않는다() {
        uploadPlan();
        release().release(PLAN, null);

        assertThatThrownBy(() -> release().release(PLAN, null))
                .isInstanceOf(PlanAlreadyReleasedException.class)
                .satisfies(e -> assertThat(((PlanAlreadyReleasedException) e).planId()).isEqualTo(PLAN));
        assertThat(publisher.sent).hasSize(1);
        assertThat(releasedAt()).isEqualTo(RELEASE_AT);
    }

    @Test
    void 없는_계획은_404이고_보내지_않는다() {
        assertThatThrownBy(() -> release().release("NO-SUCH", null))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).errorCode()).isEqualTo(ErrorCode.NOT_FOUND));
        assertThat(publisher.sent).isEmpty();
    }

    // ───────── 동시 발행 ─────────

    @Test
    void 두_사람이_동시에_발행하면_한_번만_보내고_다른_하나는_409다() throws Exception {
        uploadPlan();
        CountDownLatch firstPublishing = new CountDownLatch(1);
        CountDownLatch letGo = new CountDownLatch(1);
        publisher.holdNext(firstPublishing, letGo);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Object> first = pool.submit(() -> call(PLAN));
            assertThat(firstPublishing.await(10, TimeUnit.SECONDS)).isTrue();
            // 첫 요청은 RELEASED로 바꾼 뒤 PUBACK을 기다리는 중(커밋 전). 두 번째 요청을 보낸다
            Future<Object> second = pool.submit(() -> call(PLAN));
            Thread.sleep(300); // 두 번째가 행 잠금에서 기다리게 한다
            assertThat(second.isDone()).isFalse();
            letGo.countDown();

            List<Object> results = List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS));
            assertThat(results).filteredOn(r -> r instanceof PlanResponse).hasSize(1);
            assertThat(results).filteredOn(r -> r instanceof PlanAlreadyReleasedException).hasSize(1);
        } finally {
            pool.shutdownNow();
        }
        assertThat(publisher.sent).hasSize(1);
        assertThat(status()).isEqualTo("RELEASED");
    }

    @Test
    void 먼저_온_발행이_MQTT에서_실패하면_기다리던_발행이_이어서_성공한다() throws Exception {
        uploadPlan();
        publisher.failNext(PublishException.Kind.NOT_SENT);
        CountDownLatch firstPublishing = new CountDownLatch(1);
        CountDownLatch letGo = new CountDownLatch(1);
        publisher.holdNext(firstPublishing, letGo);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Object> first = pool.submit(() -> call(PLAN));
            assertThat(firstPublishing.await(10, TimeUnit.SECONDS)).isTrue();
            Future<Object> second = pool.submit(() -> call(PLAN));
            Thread.sleep(300);
            letGo.countDown();

            assertThat(first.get(10, TimeUnit.SECONDS)).isInstanceOf(PlanPublishFailedException.class);
            assertThat(second.get(10, TimeUnit.SECONDS)).isInstanceOf(PlanResponse.class);
        } finally {
            pool.shutdownNow();
        }
        assertThat(publisher.acked).hasSize(1);
        assertThat(status()).isEqualTo("RELEASED");
    }

    // ───────── MQTT 실패와 재시도 ─────────

    @Test
    void 보내기_전에_실패하면_성공을_돌려주지_않고_VALIDATED로_남아_다시_발행할_수_있다() {
        uploadPlan();
        publisher.failNext(PublishException.Kind.NOT_SENT);

        assertThatThrownBy(() -> release().release(PLAN, null))
                .isInstanceOf(PlanPublishFailedException.class)
                .satisfies(e -> {
                    PlanPublishFailedException f = (PlanPublishFailedException) e;
                    assertThat(f.planId()).isEqualTo(PLAN);
                    assertThat(f.kind()).isEqualTo(PublishException.Kind.NOT_SENT);
                });
        assertThat(publisher.sent).isEmpty();
        assertThat(status()).isEqualTo("VALIDATED");
        assertThat(releasedAt()).isNull();

        clock.advance(java.time.Duration.ofMinutes(3));
        PlanResponse res = release().release(PLAN, null);

        assertThat(res.status()).isEqualTo("RELEASED");
        assertThat(publisher.acked).hasSize(1);
        assertThat(status()).isEqualTo("RELEASED");
    }

    @Test
    void PUBACK_시간_초과는_수신_불명으로_실패하고_재시도는_같은_msg_id와_version으로_보낸다() {
        uploadPlan();
        publisher.failNext(PublishException.Kind.UNCONFIRMED);

        assertThatThrownBy(() -> release().release(PLAN, null))
                .isInstanceOf(PlanPublishFailedException.class)
                .satisfies(e -> assertThat(((PlanPublishFailedException) e).kind())
                        .isEqualTo(PublishException.Kind.UNCONFIRMED));
        assertThat(status()).isEqualTo("VALIDATED");
        assertThat(publisher.sent).hasSize(1); // 브로커에 갔을 수도 있다

        clock.advance(java.time.Duration.ofSeconds(30));
        release().release(PLAN, null);

        assertThat(publisher.sent).hasSize(2);
        JsonNode firstTry = json.readTree(publisher.sent.get(0).payload());
        JsonNode retry = json.readTree(publisher.sent.get(1).payload());
        // 받는 쪽(msg_id 중복 무시, FMS 같은 version 무시)이 두 번째를 새 릴리스로 보지 않는다
        assertThat(retry.get("msg_id")).isEqualTo(firstTry.get("msg_id"));
        assertThat(retry.get("version")).isEqualTo(firstTry.get("version"));
        assertThat(retry.get("items")).isEqualTo(firstTry.get("items"));
        assertThat(status()).isEqualTo("RELEASED");
    }

    @Test
    void 다른_계획은_msg_id가_다르다() {
        uploadPlan();
        ctx.getBean(PlanStoreService.class).save("other".getBytes(StandardCharsets.UTF_8), new ValidatedPlan("PLAN-2",
                List.of(new PlanLine(2, 1, "WAV", 1, null, Priority.NORMAL, null))), null);

        release().release(PLAN, null);
        release().release("PLAN-2", null);

        assertThat(json.readTree(publisher.acked.get(0).payload()).get("msg_id"))
                .isNotEqualTo(json.readTree(publisher.acked.get(1).payload()).get("msg_id"));
    }

    Object call(String planId) {
        try {
            return release().release(planId, null);
        } catch (RuntimeException e) {
            return e;
        }
    }

    @Configuration
    @EnableTransactionManagement
    static class TxConfig {
        @Bean
        PlatformTransactionManager transactionManager() {
            return new DataSourceTransactionManager(dataSource);
        }
    }
}
