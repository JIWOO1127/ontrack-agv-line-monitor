package com.sfaas3.team3.tracking.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.sfaas3.team3.tracking.domain.EquipEventEntry;
import com.sfaas3.team3.tracking.domain.EquipState;
import com.sfaas3.team3.tracking.domain.EquipmentEvent;
import com.sfaas3.team3.tracking.domain.KitEvent;
import com.sfaas3.team3.tracking.support.RequiresDocker;
import com.sfaas3.team3.tracking.support.TrackingDb;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * 재시작 복구 조회 (#37). 이력이 쌓여도 필요한 만큼만 읽고, 결과는 고치기 전 SQL과 같아야 한다.
 * 고치기 전 SQL을 이 테스트에 그대로 남겨 두고 같은 데이터에서 비교한다.
 */
@Testcontainers
@RequiresDocker
class RestoreReadPostgresTest {

    private static final int PER_EQUIP = 20;
    private static final Instant T0 = Instant.parse("2026-12-17T00:00:00Z");

    @Container
    static final PostgreSQLContainer PG = TrackingDb.container();

    private static JdbcTemplate jdbc;
    private static TransactionTemplate tx;
    private JdbcTrackingRepository repository;

    @BeforeAll
    static void migrate() {
        jdbc = TrackingDb.migrate(PG);
        tx = new TransactionTemplate(new DataSourceTransactionManager(jdbc.getDataSource()));
    }

    @BeforeEach
    void setUp() {
        TrackingDb.clear(jdbc);
        repository = new JdbcTrackingRepository(jdbc);
    }

    // ---- 읽는 양 ----

    @Test
    void 설비_상태_이력은_쌓인_행_수와_관계없이_설비마다_필요한_만큼만_읽는다() {
        jdbc.update("INSERT INTO equipment_event (equip_id, from_state, to_state, at) "
                + "SELECT 'E-' || (g % 10), 'IDLE', 'RUN', now() + g * interval '1 second' FROM generate_series(1, 20000) g");
        jdbc.execute("ANALYZE equipment_event");

        long read = rowsRead("equipment_event", () -> assertThat(loadEquipmentEvents()).hasSize(10 * PER_EQUIP));

        assertThat(read).isLessThanOrEqualTo(10 * (PER_EQUIP + 5)); // 5: 다음 설비 찾기, 같은 시각 확인용 여유
    }

    @Test
    void 설비_이벤트는_쌓인_행_수와_관계없이_설비마다_필요한_만큼만_읽는다() {
        jdbc.update("INSERT INTO equip_event_message (msg_id, equip_id, event_type, ts, received_at) "
                + "SELECT 'm-' || g, 'E-' || (g % 10), 'FAULT', now() + g * interval '1 second', now() "
                + "FROM generate_series(1, 20000) g");
        jdbc.execute("ANALYZE equip_event_message");

        long read = rowsRead("equip_event_message",
                () -> assertThat(repository.loadRecentEquipEvents(PER_EQUIP)).hasSize(10 * PER_EQUIP));

        assertThat(read).isLessThanOrEqualTo(10 * (PER_EQUIP + 5));
    }

    // ---- 고치기 전 SQL과 같은 결과 ----

    @Test
    void 설비_상태_이력은_같은_시각과_20건_미만이_섞여도_고치기_전과_행과_순서가_같다() {
        Random random = new Random(37);
        EquipState[] states = EquipState.values();
        for (int i = 0; i < 1500; i++) {
            // 설비마다 건수가 다르다(E-0이 많고 E-9는 적다). 시각은 60개 값 중 하나라 같은 시각과 늦게 온 옛 시각이 섞인다
            int equip = Math.min(random.nextInt(10), random.nextInt(10));
            repository.saveEquipmentEvents(List.of(new EquipmentEvent("E-" + equip, states[random.nextInt(states.length)],
                    states[random.nextInt(states.length)], T0.plusSeconds(random.nextInt(60)), i % 7 == 0 ? "AL-" + i : null)));
        }
        repository.saveEquipmentEvents(List.of(new EquipmentEvent("Z-1", null, EquipState.RUN, T0, null))); // 1건뿐인 설비

        assertThat(loadEquipmentEvents()).isNotEmpty().isEqualTo(oldEquipmentEvents());
    }

    @Test
    void 설비_이벤트는_같은_시각과_20건_미만이_섞여도_고치기_전과_행과_순서가_같다() {
        saveRandomEquipEvents(new Random(37), 1500);

        assertThat(repository.loadRecentEquipEvents(PER_EQUIP)).isNotEmpty().isEqualTo(oldEquipEvents());
    }

    @Test
    void 최신_키트_이벤트는_같은_시각이_섞이고_키트를_안_쓰는_설비가_있어도_고치기_전과_같다() {
        for (int seed = 0; seed < 5; seed++) {
            TrackingDb.clear(jdbc);
            saveRandomEquipEvents(new Random(seed), 400);

            assertThat(repository.loadLatestKitEvents()).as("seed %d", seed).isNotEmpty().isEqualTo(oldKitEvents());
        }
    }

    @Test
    void 최신_키트_이벤트와_같은_시각의_다른_이벤트나_재고가_빈_행은_고르지_않는다() {
        repository.saveEquipEvent(event("m-1", "S4-EQ1", "FAULT", null, null, T0));
        insertKitWithoutStock("m-2", "S4-EQ1", "KIT-S1", T0);
        repository.saveEquipEvent(event("m-3", "S4-EQ1", "KIT_CONSUMED", "KIT-S2", 8, T0));
        repository.saveEquipEvent(event("m-4", "S4-EQ1", "KIT_CONSUMED", "KIT-S1", 3, T0));
        repository.saveEquipEvent(event("m-5", "S4-EQ1", "KIT_SUPPLIED", "KIT-S1", 9, T0)); // 같은 시각: 먼저 저장된 m-4가 남는다

        assertThat(repository.loadLatestKitEvents()).extracting(KitEvent::msgId).containsExactly("m-4", "m-3");
        assertThat(repository.loadLatestKitEvents()).isEqualTo(oldKitEvents());
    }

    @Test
    void 이력이_없으면_빈_목록() {
        assertThat(repository.loadAll().equipmentEvents()).isEmpty();
        assertThat(repository.loadRecentEquipEvents(PER_EQUIP)).isEmpty();
        assertThat(repository.loadLatestKitEvents()).isEmpty();
    }

    // ---- 도움 ----

    private List<EquipmentEvent> loadEquipmentEvents() {
        return repository.loadAll().equipmentEvents();
    }

    /** 한 트랜잭션 안에서 이 표의 행을 몇 개 읽었는지 PostgreSQL 통계로 센다(순차 스캔 + 인덱스로 가져온 행) */
    private static long rowsRead(String table, Runnable read) {
        return tx.execute(status -> {
            read.run();
            return jdbc.queryForObject("SELECT seq_tup_read + idx_tup_fetch FROM pg_stat_xact_user_tables WHERE relname = ?",
                    Long.class, table);
        });
    }

    private void saveRandomEquipEvents(Random random, int count) {
        for (int i = 0; i < count; i++) {
            int equip = Math.min(random.nextInt(10), random.nextInt(10));
            Instant ts = T0.plusSeconds(random.nextInt(60));
            boolean kit = equip % 3 == 0 && random.nextBoolean(); // 키트 이벤트는 일부 설비만 보낸다
            repository.saveEquipEvent(kit
                    ? event("m-" + i, "E-" + equip, random.nextBoolean() ? "KIT_CONSUMED" : "KIT_SUPPLIED",
                            "KIT-S" + (1 + random.nextInt(3)), random.nextInt(10) - 2, ts)
                    : event("m-" + i, "E-" + equip, "JUDGMENT", null, null, ts));
        }
    }

    private static EquipEventEntry event(String msgId, String equipId, String type, String kitCode, Integer stock, Instant ts) {
        return new EquipEventEntry(msgId, equipId, type, null, null, null, null, kitCode, null, stock, ts, ts);
    }

    private static void insertKitWithoutStock(String msgId, String equipId, String kitCode, Instant ts) {
        jdbc.update("INSERT INTO equip_event_message (msg_id, equip_id, event_type, kit_code, ts, received_at) "
                + "VALUES (?, ?, 'KIT_CONSUMED', ?, ?::timestamptz, ?::timestamptz)", msgId, equipId, kitCode, ts.toString(),
                ts.toString());
    }

    // ---- 고치기 전 SQL (#37 이전의 JdbcTrackingRepository 그대로) ----

    private static List<EquipmentEvent> oldEquipmentEvents() {
        return jdbc.query("""
                SELECT equip_id, from_state, to_state, at, alarm_code FROM (
                    SELECT e.*, row_number() OVER (PARTITION BY equip_id ORDER BY at DESC, id DESC) AS rn
                    FROM equipment_event e) recent
                WHERE rn <= ?
                ORDER BY equip_id, at, id
                """, (rs, n) -> new EquipmentEvent(rs.getString("equip_id"),
                        rs.getString("from_state") == null ? null : EquipState.valueOf(rs.getString("from_state")),
                        EquipState.valueOf(rs.getString("to_state")),
                        rs.getObject("at", OffsetDateTime.class).toInstant(), rs.getString("alarm_code")), PER_EQUIP);
    }

    private static List<EquipEventEntry> oldEquipEvents() {
        return jdbc.query("""
                SELECT * FROM (
                    SELECT m.*, row_number() OVER (PARTITION BY equip_id ORDER BY ts DESC, id DESC) AS rn
                    FROM equip_event_message m) t
                WHERE rn <= ?
                ORDER BY equip_id, ts, id
                """, (rs, n) -> event(rs.getString("msg_id"), rs.getString("equip_id"), rs.getString("event_type"),
                        rs.getString("kit_code"), rs.getObject("stock", Integer.class),
                        rs.getObject("ts", OffsetDateTime.class).toInstant()), PER_EQUIP);
    }

    private static List<KitEvent> oldKitEvents() {
        return jdbc.query("""
                SELECT DISTINCT ON (equip_id, kit_code) id, msg_id, equip_id, kit_code, stock, ts
                FROM equip_event_message
                WHERE event_type IN ('KIT_CONSUMED', 'KIT_SUPPLIED')
                  AND kit_code IS NOT NULL AND stock IS NOT NULL
                ORDER BY equip_id, kit_code, ts DESC, id ASC
                """, (rs, n) -> new KitEvent(rs.getLong("id"), rs.getString("msg_id"), rs.getString("equip_id"),
                        rs.getString("kit_code"), rs.getInt("stock"), rs.getObject("ts", OffsetDateTime.class).toInstant()));
    }
}
