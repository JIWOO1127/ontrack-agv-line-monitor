package com.sfaas3.team3.tracking.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sfaas3.team3.tracking.domain.FmsTask;
import com.sfaas3.team3.tracking.support.RequiresDocker;
import com.sfaas3.team3.tracking.support.TrackingDb;
import com.sfaas3.team3.tracking.dto.KitStockResponse;
import com.sfaas3.team3.tracking.service.HandleResult;
import com.sfaas3.team3.tracking.service.TrackingService;
import com.sfaas3.team3.tracking.support.Messages;
import com.sfaas3.team3.tracking.support.TestMasterData;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.List;
import java.time.Instant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** 운영 마이그레이션(V8 포함)만 적용한 실제 PostgreSQL 17에서 KIT_SUPPLY 저장·복원·제약을 확인한다 (T3-71, T3-79). */
@Testcontainers
@RequiresDocker
class KitSupplyPostgresTest {

    private static final Instant T0 = Instant.parse("2026-11-18T09:50:00Z");

    @Container
    static final PostgreSQLContainer PG = TrackingDb.container();

    private static JdbcTemplate jdbc;
    private JdbcTrackingRepository repository;

    @BeforeAll
    static void migrateAndApplyProposal() {
        jdbc = TrackingDb.migrate(PG);
    }

    @BeforeEach
    void setUp() {
        TrackingDb.clear(jdbc);
        repository = new JdbcTrackingRepository(jdbc);
    }

    @Test
    void KIT_SUPPLY의_키트와_수량을_저장하고_복원하며_낮은_revision은_무시한다() {
        FmsTask assigned = kitSupply("ASSIGNED", 4, 2, T0);
        repository.saveTask(assigned, "msg-2", null);
        repository.saveTask(kitSupply("TO_PICKUP", 9, 1, T0.minusSeconds(1)), "msg-1", null);

        FmsTask restored = repository.loadTasks(T0.minusSeconds(1)).tasks().getFirst();

        assertThat(restored).isEqualTo(assigned);
        assertThat(jdbc.queryForMap("SELECT kit_code, qty, revision FROM fms_task WHERE task_id = ?",
                assigned.taskId()))
                .containsEntry("kit_code", "KIT-S2")
                .containsEntry("qty", 4)
                .containsEntry("revision", 2L);
    }

    @Test
    void higherRevisionUpdatesSupplyQuantityAndEqualRevisionDoesNotOverwriteIt() {
        repository.saveTask(kitSupply("ASSIGNED", 4, 1, T0), "assigned", null);
        FmsTask updated = kitSupply("TO_DROPOFF", 6, 2, T0.plusSeconds(1));
        repository.saveTask(updated, "updated", "ASSIGNED");
        repository.saveTask(kitSupply("COMPLETED", 9, 2, T0.plusSeconds(2)), "equal-revision", "TO_DROPOFF");

        assertThat(repository.loadTasks(T0).tasks()).containsExactly(updated);
    }

    @Test
    void restartingServiceRestoresInboundAndCompletionRemovesIt() {
        repository.saveTask(kitSupply("ASSIGNED", 4, 1, T0), "assigned", null);
        Clock clock = Clock.fixed(T0.plusSeconds(1), ZoneOffset.UTC);
        TrackingService restarted = new TrackingService(TestMasterData.basic(), clock, repository, List.of());
        restarted.restore();
        assertThat(KitStockResponse.from(restarted.kitStock("S2", "KIT-S2").orElseThrow()).inboundQty())
                .isEqualTo(4);
        Messages.Msg completed = new Messages(clock).fmsTask(kitSupply("ASSIGNED", 4, 1, T0).taskId(),
                        "COMPLETED", 2).with("type", "KIT_SUPPLY").with("kit_code", "KIT-S2")
                .with("qty", 4).with("to_station", "ST-S2-S");
        assertThat(restarted.handle(completed.topic(), completed.json()).status())
                .isEqualTo(HandleResult.Status.ACCEPTED);
        assertThat(KitStockResponse.from(restarted.kitStock("S2", "KIT-S2").orElseThrow()).inboundQty())
                .isZero();
        TrackingService afterCompletion = new TrackingService(TestMasterData.basic(), clock, repository, List.of());
        afterCompletion.restore();
        assertThat(KitStockResponse.from(afterCompletion.kitStock("S2", "KIT-S2").orElseThrow()).inboundQty())
                .isZero();
    }

    @Test
    void DB는_qty_0과_KIT_SUPPLY의_필수값_누락을_거부한다() {
        assertThatThrownBy(() -> insertRaw("invalid-qty", "KIT-S2", 0))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> insertRaw("missing-kit", null, 4))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> insertRaw("missing-qty", "KIT-S2", null))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void BODY_TRANSFER는_키트_필드가_없어도_저장된다() {
        jdbc.update("""
                INSERT INTO fms_task (task_id, type, status, revision, ts, received_at)
                VALUES ('body-1', 'BODY_TRANSFER', 'ASSIGNED', 1, now(), now())
                """);

        assertThat(jdbc.queryForObject("SELECT count(*) FROM fms_task", Integer.class)).isEqualTo(1);
    }

    private void insertRaw(String taskId, String kitCode, Integer qty) {
        jdbc.update("""
                INSERT INTO fms_task (task_id, type, status, kit_code, qty, revision, ts, received_at)
                VALUES (?, 'KIT_SUPPLY', 'ASSIGNED', ?, ?, 1, now(), now())
                """, taskId, kitCode, qty);
    }

    private static FmsTask kitSupply(String status, int qty, long revision, Instant ts) {
        return new FmsTask("SUP-S2-KIT-S2-1794994200000", "KIT_SUPPLY", status,
                null, null, null, null, null, "ST-KT", "ST-S2-S", "KIT-S2", qty,
                "AGV-P01", 48, null, revision, ts, ts.plusMillis(80));
    }
}
