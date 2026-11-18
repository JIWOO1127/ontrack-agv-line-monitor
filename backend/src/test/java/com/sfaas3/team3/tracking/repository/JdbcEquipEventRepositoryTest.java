package com.sfaas3.team3.tracking.repository;

import static com.sfaas3.team3.tracking.support.TrackingDb.count;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sfaas3.team3.tracking.domain.EquipEventEntry;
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
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * 설비 이벤트 저장·복구 (V6__create_equip_event_message.sql, T3-47) — 실제 PostgreSQL 17 + 운영 마이그레이션.
 * Docker가 없는 PC에서는 건너뛰고, CI에서는 항상 돈다(@RequiresDocker, decision D-048).
 */
@Testcontainers
@RequiresDocker
class JdbcEquipEventRepositoryTest {

    private static final String EQUIP = "S2-EQ1";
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
    void 같은_msg_id를_두_번_저장해도_1줄() {
        EquipEventEntry event = kitConsumed("m-1", EQUIP, 5, T0);

        repository.saveEquipEvent(event);
        repository.saveEquipEvent(event);

        assertThat(count(jdbc, "equip_event_message")).isEqualTo(1);
    }

    @Test
    void 저장한_이벤트는_모든_필드가_그대로_읽힌다_빈_칸은_null() {
        EquipEventEntry judgment = new EquipEventEntry("m-1", "S2-EQ2", "JUDGMENT", "PV5-261116-0003", "NG", "NG03",
                null, null, null, null, T0, T0_RECEIVED);
        EquipEventEntry supplied = new EquipEventEntry("m-2", EQUIP, "KIT_SUPPLIED", null, null, null,
                null, "KIT-S2", 3, 8, T0, T0_RECEIVED);
        EquipEventEntry fault = new EquipEventEntry("m-3", EQUIP, "FAULT", null, null, null,
                "EQ_FAULT", null, null, null, T0.plusSeconds(1), T0_RECEIVED.plusSeconds(1));

        repository.saveEquipEvent(judgment);
        repository.saveEquipEvent(supplied);
        repository.saveEquipEvent(fault);

        assertThat(repository.loadRecentEquipEvents(20)).containsExactlyInAnyOrder(judgment, supplied, fault);
    }

    @Test
    void 표의_CHECK가_범위_밖_값을_막는다() {
        EquipEventEntry badQty = new EquipEventEntry("m-1", EQUIP, "KIT_SUPPLIED", null, null, null,
                null, "KIT-S2", 0, 8, T0, T0_RECEIVED);

        assertThatThrownBy(() -> repository.saveEquipEvent(badQty))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    // ---- 복구 ----

    @Test
    void 복구는_설비마다_ts가_늦은_20개를_설비별_ts_순서로_읽는다() {
        for (int i = 0; i < 22; i++) { // S2-EQ1 22개: 0, 1번이 빠진다. 저장 순서를 뒤집어도 ts로 고른다
            int n = 21 - i;
            repository.saveEquipEvent(kitConsumed("a-" + n, EQUIP, n, T0.plusSeconds(n)));
        }
        repository.saveEquipEvent(kitConsumed("b-1", "S3-EQ1", 1, T0));

        List<EquipEventEntry> loaded = repository.loadRecentEquipEvents(20);

        assertThat(loaded).filteredOn(e -> e.equipId().equals(EQUIP)).extracting(EquipEventEntry::stock)
                .containsExactly(2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21);
        assertThat(loaded).filteredOn(e -> e.equipId().equals("S3-EQ1")).hasSize(1);
    }

    @Test
    void 음수_stock도_저장하고_복구한다() { // 11/18 결정: V6에 stock >= 0 CHECK를 두지 않는다
        repository.saveEquipEvent(kitConsumed("neg-1", EQUIP, -3, T0));

        List<EquipEventEntry> loaded = repository.loadRecentEquipEvents(20);

        assertThat(loaded).extracting(EquipEventEntry::stock).containsExactly(-3);
    }

    @Test
    void 서버를_다시_켜면_설비_이벤트를_복구하고_알림은_보내지_않으며_같은_msg_id는_중복으로_막는다() {
        MutableClock clock = new MutableClock(T0);
        Messages msg = new Messages(clock);
        TrackingService first = new TrackingService(TestMasterData.basic(), clock, repository, List.of());
        Msg event = msg.equipEvent(EQUIP, "kit-consumed");
        assertThat(first.handle(event.topic(), event.json()).status()).isEqualTo(Status.ACCEPTED);
        Msg data = msg.equipData("Q-CV1");
        assertThat(first.handle(data.topic(), data.json()).status()).isEqualTo(Status.ACCEPTED);
        assertThat(count(jdbc, "equip_event_message")).isEqualTo(1); // data는 저장하지 않는다

        clock.advance(Duration.ofMinutes(1));
        List<TrackingChange> changes = new ArrayList<>();
        TrackingService restarted = new TrackingService(TestMasterData.basic(), clock,
                new JdbcTrackingRepository(jdbc), List.of(changes::add));
        restarted.restore();

        assertThat(restarted.equipEvents(EQUIP)).isEqualTo(first.equipEvents(EQUIP));
        assertThat(restarted.equipValues("Q-CV1")).isEmpty(); // values는 DB에 없다: 다음 data까지 null
        assertThat(changes).isEmpty();                         // 복구 중에는 보내지 않는다 (D-044)
        assertThat(restarted.handle(event.topic(), event.json()).status()).isEqualTo(Status.DUPLICATE);
    }

    private static EquipEventEntry kitConsumed(String msgId, String equipId, int stock, Instant ts) {
        return new EquipEventEntry(msgId, equipId, "KIT_CONSUMED", "PV5-261116-0003", null, null, null, "KIT-S2",
                null, stock, ts, ts.plusMillis(80));
    }
}
