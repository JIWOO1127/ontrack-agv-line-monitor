package com.sfaas3.team3.tracking.repository;

import static com.sfaas3.team3.tracking.support.TrackingDb.count;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import com.sfaas3.team3.tracking.domain.EquipEventEntry;
import com.sfaas3.team3.tracking.domain.KitEvent;
import com.sfaas3.team3.tracking.domain.KitStock;
import com.sfaas3.team3.tracking.service.HandleResult;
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
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.OptionalLong;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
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
 * 셀 키트 재고 저장·복원 (T3-64) — 실제 PostgreSQL 17 + 운영 마이그레이션 + 트랜잭션.
 * 운영처럼 handle()을 트랜잭션 안에서 부른다: 현재값은 커밋된 신규 이벤트만, 같은 ts는 먼저 저장된 행(id 작은 것).
 * 재시작은 새 TrackingService + restore()로 흉내 낸다.
 */
@Testcontainers
@RequiresDocker
class KitStockPostgresTest {

    private static final Instant T0 = Instant.parse("2026-11-18T01:00:00Z");

    @Container
    static final PostgreSQLContainer PG = TrackingDb.container();

    private static JdbcTemplate jdbc;
    private static TransactionTemplate tx;

    private final MutableClock clock = new MutableClock(T0);
    private final Messages msg = new Messages(clock);
    private final List<TrackingChange> changes = Collections.synchronizedList(new ArrayList<>());
    private TrackingService service;
    private ExecutorService pool;

    @BeforeAll
    static void migrate() {
        jdbc = TrackingDb.migrate(PG);
        tx = new TransactionTemplate(new DataSourceTransactionManager(jdbc.getDataSource()));
    }

    @BeforeEach
    void setUp() {
        TrackingDb.clear(jdbc);
        service = start();
    }

    @AfterEach
    void tearDown() {
        if (pool != null) {
            pool.shutdownNow();
        }
    }

    // ---- 저장소 ----

    @Test
    void 저장은_처음이면_행_id를_주고_같은_msg_id면_비어_있다() {
        JdbcTrackingRepository repository = new JdbcTrackingRepository(jdbc);
        EquipEventEntry entry = new EquipEventEntry("m-1", "S2-EQ1", "KIT_CONSUMED", "PV5-261118-0001", null, null,
                null, "KIT-S2", null, 5, T0, T0);

        OptionalLong first = repository.saveEquipEvent(entry);
        OptionalLong second = repository.saveEquipEvent(entry);

        assertThat(first).isPresent();
        assertThat(second).isEmpty();
        assertThat(count(jdbc, "equip_event_message")).isEqualTo(1);
    }

    @Test
    void 최신_키트_이벤트는_설비_키트마다_ts가_가장_늦고_같으면_id가_작은_행() {
        JdbcTrackingRepository repository = new JdbcTrackingRepository(jdbc);
        repository.saveEquipEvent(kitEntry("m-1", "S4-EQ1", "KIT-S1", 5, T0));
        repository.saveEquipEvent(kitEntry("m-2", "S4-EQ1", "KIT-S1", 4, T0.plusSeconds(2)));
        repository.saveEquipEvent(kitEntry("m-3", "S4-EQ1", "KIT-S1", 9, T0.plusSeconds(2))); // 같은 ts, 나중 저장
        repository.saveEquipEvent(kitEntry("m-4", "S4-EQ1", "KIT-S1", 1, T0.plusSeconds(1))); // 늦게 온 옛 ts
        repository.saveEquipEvent(kitEntry("m-5", "S4-EQ1", "KIT-S2", 3, T0));
        repository.saveEquipEvent(new EquipEventEntry("m-6", "S4-EQ1", "FAULT", null, null, null, "EQ_FAULT", null,
                null, null, T0.plusSeconds(9), T0)); // 키트가 아닌 이벤트는 읽지 않는다

        assertThat(repository.loadLatestKitEvents())
                .extracting(KitEvent::msgId, KitEvent::equipId, KitEvent::kitCode, KitEvent::stock, KitEvent::ts)
                .containsExactlyInAnyOrder(
                        tuple("m-2", "S4-EQ1", "KIT-S1", 4, T0.plusSeconds(2)),
                        tuple("m-5", "S4-EQ1", "KIT-S2", 3, T0));
    }

    // ---- 재시작 복원 ----

    @Test
    void 다른_설비_이벤트가_쌓인_뒤_재시작해도_재고_기준_6조합을_복원한다() {
        accept(kitConsumed("S1-EQ1", "KIT-S1", 5));
        accept(kitConsumed("S2-EQ2", "KIT-S2", 0));
        accept(kitSupplied("S3-EQ1", "KIT-S3", 2, 4));
        accept(kitConsumed("S4-EQ1", "KIT-S1", 1));
        accept(kitConsumed("S4-EQ2", "KIT-S2", 3));
        accept(kitSupplied("S4-EQ2", "KIT-S3", 1, 1));
        // 설비별 최근 20개 복원(T3-47)에서 키트 이벤트가 밀려나도록 설비마다 25개씩 다른 이벤트를 쌓는다
        for (int i = 0; i < 25; i++) {
            clock.advance(Duration.ofSeconds(1));
            for (String equip : List.of("S1-EQ1", "S2-EQ2", "S3-EQ1", "S4-EQ1", "S4-EQ2")) {
                accept(msg.equipEvent(equip, i % 2 == 0 ? "fault" : "recover"));
            }
        }
        List<KitStock> live = service.kitStocks();

        TrackingService restarted = start();

        assertThat(restarted.kitStocks()).isEqualTo(live);
        assertThat(restarted.kitStocks()).extracting(KitStock::zoneId, KitStock::kitCode, KitStock::qty)
                .containsExactly(
                        tuple("S1", "KIT-S1", 5),
                        tuple("S2", "KIT-S2", 0),
                        tuple("S3", "KIT-S3", 4),
                        tuple("S4", "KIT-S1", 1),
                        tuple("S4", "KIT-S2", 3),
                        tuple("S4", "KIT-S3", 1));
    }

    /** V6의 CHECK (stock >= 0) 완화 변경안(docs/plan/T3-64-V8__...)이 반영되기 전에는 실패한다 */
    @Test
    void 음수_stock도_저장하고_재시작_뒤_그대로_복원한다() {
        accept(kitConsumed("S2-EQ1", "KIT-S2", -2));

        assertThat(start().kitStock("S2", "KIT-S2").orElseThrow().qty()).isEqualTo(-2);
    }

    // ---- 중복 ----

    @Test
    void 재시작_뒤_중복_기억에_없는_같은_msg_id가_와도_현재값과_발행에_다시_반영하지_않는다() {
        Msg kit = kitConsumed("S2-EQ1", "KIT-S2", 4).with("msg_id", "kit-dup-1");
        accept(kit);
        for (int i = 0; i < 25; i++) { // 최근 20개 복원에서 빠지게 해 중복 기억(메모리)에도 없게 한다
            clock.advance(Duration.ofSeconds(1));
            accept(msg.equipEvent("S2-EQ1", "fault"));
        }
        TrackingService restarted = start();
        changes.clear();

        handle(restarted, kit);

        assertThat(jdbc.queryForObject("SELECT count(*) FROM equip_event_message WHERE msg_id = ?", Integer.class,
                "kit-dup-1")).isEqualTo(1);
        assertThat(restarted.kitStock("S2", "KIT-S2").orElseThrow().qty()).isEqualTo(4);
        assertThat(kitChanges()).isEmpty();
    }

    @Test
    void 롤백된_이벤트는_현재값과_발행에_반영하지_않는다() {
        Msg kit = kitConsumed("S2-EQ1", "KIT-S2", 1);

        tx.executeWithoutResult(status -> {
            service.handle(kit.topic(), kit.json());
            status.setRollbackOnly();
        });

        assertThat(service.kitStock("S2", "KIT-S2").orElseThrow().qty()).isEqualTo(6);
        assertThat(kitChanges()).isEmpty();
        assertThat(count(jdbc, "equip_event_message")).isZero();
    }

    // ---- 같은 ts·동시 수신 ----

    @Test
    void 같은_ts면_먼저_저장된_이벤트가_현재값이고_재시작_뒤에도_같다() {
        accept(kitConsumed("S4-EQ1", "KIT-S1", 3));
        accept(kitConsumed("S4-EQ2", "KIT-S1", 9)); // 같은 ts(시계 그대로), 다른 설비

        assertThat(service.kitStock("S4", "KIT-S1").orElseThrow().qty()).isEqualTo(3);
        assertThat(start().kitStock("S4", "KIT-S1").orElseThrow().qty()).isEqualTo(3);
    }

    @Test
    void 두_설비에서_동시에_받아도_현재값은_DB_기준_최신과_같고_재시작_뒤에도_같다() throws Exception {
        clock.advance(Duration.ofSeconds(60)); // 아래 ts(T0 + 최대 44초)가 미래 시각 거부에 걸리지 않게
        Random random = new Random(64);
        pool = Executors.newFixedThreadPool(2);
        for (int round = 0; round < 5; round++) {
            List<Msg> fromEq1 = new ArrayList<>();
            List<Msg> fromEq2 = new ArrayList<>();
            for (int i = 0; i < 30; i++) {
                // ts는 5개 값 중 하나: 같은 ts와 늦게 도착한 옛 ts가 섞인다
                String ts = Messages.kst(T0, Duration.ofSeconds(round * 10L + random.nextInt(5)));
                fromEq1.add(kitConsumed("S4-EQ1", "KIT-S1", random.nextInt(20)).with("ts", ts));
                fromEq2.add(kitConsumed("S4-EQ2", "KIT-S1", random.nextInt(20)).with("ts", ts));
            }
            CountDownLatch go = new CountDownLatch(1);
            Future<?> a = pool.submit(() -> sendAll(go, fromEq1));
            Future<?> b = pool.submit(() -> sendAll(go, fromEq2));
            go.countDown();
            a.get(30, TimeUnit.SECONDS);
            b.get(30, TimeUnit.SECONDS);

            KitStock live = service.kitStock("S4", "KIT-S1").orElseThrow();
            Integer expected = jdbc.queryForObject("""
                    SELECT stock FROM equip_event_message
                    WHERE event_type IN ('KIT_CONSUMED', 'KIT_SUPPLIED') AND kit_code = 'KIT-S1'
                      AND equip_id IN ('S4-EQ1', 'S4-EQ2')
                    ORDER BY ts DESC, id ASC LIMIT 1
                    """, Integer.class);
            assertThat(live.qty()).as("round %d", round).isEqualTo(expected);
            assertThat(start().kitStock("S4", "KIT-S1").orElseThrow()).as("round %d", round).isEqualTo(live);
        }
    }

    // ---- 도움 ----

    private TrackingService start() {
        TrackingService s = new TrackingService(TestMasterData.basic(), clock, new JdbcTrackingRepository(jdbc),
                List.of(changes::add));
        s.restore();
        return s;
    }

    private void sendAll(CountDownLatch go, List<Msg> messages) {
        try {
            go.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return;
        }
        for (Msg m : messages) {
            assertThat(handle(service, m).status()).isIn(Status.ACCEPTED);
        }
    }

    /** 운영의 @Transactional 프록시처럼: 트랜잭션 안에서 처리하고 커밋한다 */
    private static HandleResult handle(TrackingService target, Msg m) {
        return tx.execute(status -> target.handle(m.topic(), m.json()));
    }

    private void accept(Msg m) {
        assertThat(handle(service, m).status()).as(m.json()).isEqualTo(Status.ACCEPTED);
    }

    private Msg kitConsumed(String equipId, String kitCode, int stock) {
        return msg.equipEvent(equipId, "kit-consumed").with("kit_code", kitCode).with("stock", stock);
    }

    private Msg kitSupplied(String equipId, String kitCode, int qty, int stock) {
        return msg.equipEvent(equipId, "kit-supplied").with("kit_code", kitCode).with("qty", qty)
                .with("stock", stock);
    }

    private List<TrackingChange> kitChanges() {
        synchronized (changes) {
            return changes.stream().filter(c -> c.kind() == TrackingChange.Kind.KIT_STOCK).toList();
        }
    }

    private static EquipEventEntry kitEntry(String msgId, String equipId, String kitCode, int stock, Instant ts) {
        return new EquipEventEntry(msgId, equipId, "KIT_CONSUMED", "PV5-261118-0001", null, null, null, kitCode,
                null, stock, ts, ts);
    }
}
