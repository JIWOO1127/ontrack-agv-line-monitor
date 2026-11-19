package com.sfaas3.team3.masterdata.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sfaas3.team3.audit.domain.AuditLog;
import com.sfaas3.team3.audit.repository.JdbcAuditLogRepository;
import com.sfaas3.team3.common.realtime.RealtimeChannels;
import com.sfaas3.team3.common.realtime.RealtimePublisher;
import com.sfaas3.team3.masterdata.domain.MasterDataChange;
import com.sfaas3.team3.masterdata.domain.MasterDataSet;
import com.sfaas3.team3.masterdata.domain.MasterDataSheets;
import com.sfaas3.team3.masterdata.domain.MasterDataSource;
import com.sfaas3.team3.masterdata.domain.MasterDataVersion;
import com.sfaas3.team3.masterdata.dto.MasterDataChangedMessage;
import com.sfaas3.team3.masterdata.mqtt.MasterDataChangedPublisher;
import com.sfaas3.team3.masterdata.repository.JdbcMasterDataVersionStore;
import com.sfaas3.team3.masterdata.repository.MasterDataFileReader;
import com.sfaas3.team3.masterdata.repository.MasterDataReader;
import com.sfaas3.team3.masterdata.repository.MasterDataVersionConflictException;
import com.sfaas3.team3.masterdata.repository.MasterDataVersionStore;
import com.sfaas3.team3.masterdata.service.MasterDataChangeNotifier;
import com.sfaas3.team3.masterdata.service.MasterDataExportService;
import com.sfaas3.team3.masterdata.service.MasterDataImportInvalidException;
import com.sfaas3.team3.masterdata.service.MasterDataImportService;
import com.sfaas3.team3.masterdata.service.MasterDataQueryService;
import com.sfaas3.team3.masterdata.service.MasterDataStartupService;
import com.sfaas3.team3.masterdata.service.MasterDataValidator;
import com.sfaas3.team3.masterdata.service.MasterDataWorkbookParser;
import com.sfaas3.team3.masterdata.support.MasterDataFixture;
import com.sfaas3.team3.masterdata.support.MasterDataTestDb;
import com.sfaas3.team3.masterdata.support.XlsxTestFiles;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * T3-24 기준정보 DB 영속화(load-to-db=true)를 실제 PostgreSQL로 확인한다. 버전 표는 사람 리뷰 전 변경안
 * docs/design/master-data-version-schema.sql을 일회용 schema에 직접 실행해 만든다(Flyway에 넣지 않음, AGENTS.md §10).
 *
 * <p>"앱 시작"은 실제 빈 메서드(MasterDataConfig.masterDataReader)를 부르는 작은 스프링 컨텍스트다. 매번 새로 띄우면 재시작이다.
 * @Transactional 프록시와 @TransactionalEventListener(커밋 후 알림)가 실제로 동작한다.
 *
 * <pre>
 * T3_IT_DB_URL=jdbc:postgresql://localhost:15432/it  T3_IT_DB_USER=it  T3_IT_DB_PASSWORD=...
 *   ./gradlew test --tests '*MasterDataVersionPostgresIntegrationTest'
 * </pre>
 */
@EnabledIfEnvironmentVariable(named = "T3_IT_DB_URL", matches = ".+")
class MasterDataVersionPostgresIntegrationTest {

    static final String REAL_DIR = MasterDataFixture.REAL_DIR.toString();
    static final String COMM = "K2"; // AGV 시트 2행(AGV-B01) comm 칸

    static MasterDataTestDb db;
    static MasterDataSet real;
    static byte[] exported;
    static long adminId;

    /** 지금 띄운 앱의 설정·알림 기록. 컨텍스트 안의 빈이 읽는다 */
    static String startDir;
    static final List<Notice> notices = new CopyOnWriteArrayList<>();

    /** 알림이 나간 순간 다른 연결에서 보인 버전 수(커밋됐는지 확인) */
    record Notice(MasterDataChangedMessage message, int committedVersions) {
    }

    JdbcTemplate jdbc = new JdbcTemplate(db.dataSource());
    AnnotationConfigApplicationContext app;

    @BeforeAll
    static void createSchema() throws Exception {
        db = MasterDataTestDb.create("it_mv");
        JdbcTemplate jdbc = new JdbcTemplate(db.dataSource());
        adminId = jdbc.queryForObject("INSERT INTO users (employee_no, password_hash, name, role) "
                + "VALUES ('00000001', 'not-a-real-hash', '관리자', 'ADMIN') RETURNING id", Long.class);
        real = new MasterDataValidator(new MasterDataFileReader()).check(MasterDataFixture.REAL_DIR).data();
        exported = new MasterDataExportService(new MasterDataQueryService(MasterDataReader.of(real))).export();
    }

    @AfterAll
    static void dropSchema() throws Exception {
        db.close();
    }

    @BeforeEach
    void emptyTable() {
        jdbc.update("TRUNCATE master_data_version CASCADE");
        notices.clear();
    }

    @AfterEach
    void stopApp() {
        if (app != null) {
            app.close();
        }
    }

    @Configuration
    @EnableTransactionManagement
    static class AppConfig {

        @Bean
        DataSource dataSource() {
            return db.dataSource();
        }

        @Bean
        JdbcTemplate jdbcTemplate(DataSource dataSource) {
            return new JdbcTemplate(dataSource);
        }

        @Bean
        PlatformTransactionManager transactionManager(DataSource dataSource) {
            return new DataSourceTransactionManager(dataSource);
        }

        @Bean
        MasterDataValidator masterDataValidator() {
            return new MasterDataValidator(new MasterDataFileReader());
        }

        @Bean
        MasterDataReader masterDataReader(MasterDataValidator validator, JdbcTemplate jdbc) {
            return new MasterDataConfig().masterDataReader(new MasterDataProperties(true, startDir, true),
                    new MasterDataStartupService(validator), jdbc);
        }

        @Bean
        MasterDataImportService masterDataImportService(MasterDataValidator validator, MasterDataReader reader,
                ApplicationEventPublisher events) {
            return new MasterDataImportService(new MasterDataWorkbookParser(), validator,
                    new MasterDataConfig().masterDataVersionStore(reader), events, Clock.systemUTC());
        }

        @Bean
        MasterDataChangeNotifier masterDataChangeNotifier(DataSource dataSource) {
            JdbcTemplate other = new JdbcTemplate(dataSource); // 반영 트랜잭션과 다른 연결
            RealtimePublisher recorder = (channel, message) -> {
                assertThat(channel).isEqualTo(RealtimeChannels.MASTER_DATA);
                notices.add(new Notice((MasterDataChangedMessage) message,
                        other.queryForObject("SELECT count(*) FROM master_data_version", Integer.class)));
            };
            return new MasterDataChangeNotifier(recorder,
                    new StaticListableBeanFactory().getBeanProvider(MasterDataChangedPublisher.class));
        }

        @Bean
        MasterDataQueryService masterDataQueryService(MasterDataReader reader) {
            return new MasterDataQueryService(reader);
        }
    }

    /** 앱을 (다시) 띄운다 */
    void start(String dir) {
        stopApp();
        startDir = dir;
        app = new AnnotationConfigApplicationContext(AppConfig.class);
    }

    MasterDataImportService importService() {
        return app.getBean(MasterDataImportService.class);
    }

    MasterDataVersion current() {
        return ((MasterDataVersionStore) app.getBean(MasterDataReader.class)).current();
    }

    List<Long> storedVersions() {
        return jdbc.queryForList("SELECT version FROM master_data_version ORDER BY version", Long.class);
    }

    List<AuditLog> auditLogs() {
        return new JdbcAuditLogRepository(jdbc).findAll();
    }

    /** 버전 1(real)과 AGV-B01 comm만 다른 기준정보. 저장소 apply가 같은 내용으로 보고 건너뛰지 않게 한다 */
    static MasterDataSet changedReal() {
        Map<String, com.sfaas3.team3.masterdata.domain.SheetData> sheets = new java.util.LinkedHashMap<>();
        for (String file : real.files()) {
            com.sfaas3.team3.masterdata.domain.SheetData s = real.sheet(file);
            if (file.equals("agvs.json")) {
                List<Map<String, Object>> rows = new ArrayList<>(s.rows());
                Map<String, Object> first = new java.util.LinkedHashMap<>(rows.getFirst());
                first.put("comm", "동시 반영 시험");
                rows.set(0, first);
                s = new com.sfaas3.team3.masterdata.domain.SheetData(file, s.sheet(), s.columns(), rows);
            }
            sheets.put(file, s);
        }
        return new MasterDataSet(sheets);
    }

    static byte[] withComm(String text) {
        return XlsxTestFiles.editSheet(exported, "agvs.json", XlsxTestFiles.setText(COMM, text));
    }

    // ---- 시작 정책 ----

    @Test
    void 버전_표가_비었을_때만_시작_JSON을_FILE_버전_1로_넣고_다음_시작부터는_JSON을_읽지_않는다() {
        start(REAL_DIR);

        assertThat(storedVersions()).containsExactly(1L);
        Map<String, Object> v1 = jdbc.queryForMap(
                "SELECT source, applied_by, file_sha256, jsonb_typeof(data) AS t FROM master_data_version");
        assertThat(v1).containsEntry("source", "FILE").containsEntry("applied_by", null)
                .containsEntry("file_sha256", null).containsEntry("t", "object");
        MasterDataVersion current = current();
        assertThat(current.version()).isEqualTo(1);
        for (String file : MasterDataSheets.fileNames()) {
            // jsonb 왕복 후에도 열 이름·값·자료형(Integer/Double)·열 순서가 JSON과 같다
            assertThat(current.data().rows(file)).as(file).isEqualTo(real.rows(file));
            assertThat(List.copyOf(current.data().rows(file).getFirst().keySet())).as(file)
                    .isEqualTo(real.sheet(file).columns());
        }

        // 재시작: 폴더가 없어도 DB 최신 버전으로 뜬다(JSON을 읽지 않는다). 버전 1이 두 번 생기지 않는다
        start("no-such-dir");
        assertThat(storedVersions()).containsExactly(1L);
        assertThat(current().data().rows("zones.json")).isEqualTo(real.rows("zones.json"));
    }

    @Test
    void 버전_표가_비었는데_JSON이_틀리면_아무것도_넣지_않고_시작을_멈춘다() {
        assertThatThrownBy(() -> start("no-such-dir"))
                .hasRootCauseInstanceOf(com.sfaas3.team3.masterdata.service.MasterDataInvalidException.class);
        assertThat(storedVersions()).isEmpty();
    }

    @Test
    void 재시작해도_마지막으로_반영한_데이터와_버전_반영자_출처_해시가_유지된다() throws Exception {
        start(REAL_DIR);
        byte[] file = withComm("재시작 뒤에도");
        MasterDataImportService.Applied applied = importService().apply(file, 1, adminId);
        assertThat(applied.version()).isEqualTo(2);

        start(REAL_DIR); // 재시작. JSON은 그대로지만 DB 최신(버전 2)을 쓴다

        MasterDataVersion current = current();
        assertThat(current.version()).isEqualTo(2);
        assertThat(current.source()).isEqualTo(MasterDataSource.IMPORT);
        assertThat(current.appliedBy()).isEqualTo(adminId);
        assertThat(current.appliedAt()).isEqualTo(applied.appliedAt());
        assertThat(current.data().rows("agvs.json").getFirst()).containsEntry("comm", "재시작 뒤에도");
        assertThat(jdbc.queryForObject("SELECT file_sha256 FROM master_data_version WHERE version = 2", String.class))
                .isEqualTo(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(file)));
        assertThat(importService().preview(file).currentVersion()).isEqualTo(2);
        assertThat(auditLogs()).singleElement().satisfies(log -> {
            assertThat(log.actorId()).isEqualTo(adminId);
            assertThat(log.action()).isEqualTo("MASTER_DATA_IMPORT");
            assertThat(log.target()).isEqualTo("master-data");
            assertThat(log.version()).isEqualTo(2);
            assertThat(log.occurredAt()).isEqualTo(applied.appliedAt());
        });
    }

    @Test
    void 감사_이력은_FILE을_빼고_같은_시각이면_버전_내림차순으로_안정적으로_정렬한다() {
        start(REAL_DIR);
        Instant tied = Instant.parse("2026-11-17T01:02:03Z");
        jdbc.update("INSERT INTO master_data_version (version, applied_at, applied_by, source, data) "
                        + "SELECT 2, CAST(? AS timestamptz), ?, 'IMPORT', data FROM master_data_version WHERE version = 1",
                tied.atOffset(java.time.ZoneOffset.UTC), adminId);
        jdbc.update("INSERT INTO master_data_version (version, applied_at, applied_by, source, data) "
                        + "SELECT 3, CAST(? AS timestamptz), ?, 'IMPORT', data FROM master_data_version WHERE version = 1",
                tied.atOffset(java.time.ZoneOffset.UTC), adminId);

        assertThat(auditLogs()).extracting(AuditLog::version).containsExactly(3L, 2L);
        assertThat(auditLogs()).allSatisfy(log -> {
            assertThat(log.actorId()).isEqualTo(adminId);
            assertThat(log.occurredAt()).isEqualTo(tied);
            assertThat(log.action()).isEqualTo("MASTER_DATA_IMPORT");
            assertThat(log.target()).isEqualTo("master-data");
        });
    }

    // ---- 반영 ----

    @Test
    void 반영한_버전을_조회와_내보내기가_같이_읽고_알림은_커밋_뒤_한_번이다() {
        start(REAL_DIR);

        importService().apply(withComm("조회와 내보내기"), 1, adminId);

        MasterDataQueryService query = app.getBean(MasterDataQueryService.class);
        assertThat(query.rows("agvs").getFirst()).containsEntry("comm", "조회와 내보내기");
        assertThat(query.findApiSheet("agvs").orElseThrow().rows().getFirst().keySet())
                .containsExactlyElementsOf(real.sheet("agvs.json").columns());
        byte[] export = new MasterDataExportService(query).export();
        MasterDataSet reread = new MasterDataWorkbookParser().parse(export).data();
        assertThat(reread.rows("agvs.json").getFirst()).containsEntry("comm", "조회와 내보내기");
        assertThat(reread.rows("zones.json")).isEqualTo(real.rows("zones.json"));

        assertThat(notices).singleElement().satisfies(n -> {
            assertThat(n.message().version()).isEqualTo(2);
            assertThat(n.committedVersions()).as("알림 순간 다른 연결에서 새 버전이 보인다 = 커밋 후").isEqualTo(2);
        });
    }

    @Test
    void 같은_버전으로_동시에_반영해도_하나만_저장되고_알림도_한_번이다() throws Exception {
        start(REAL_DIR);
        int n = 8;
        ExecutorService pool = Executors.newFixedThreadPool(n);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<MasterDataImportService.Applied>> results = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            byte[] file = withComm("동시 " + i); // 모두 다른 내용, 같은 If-Match 1
            results.add(pool.submit(() -> {
                go.await();
                return importService().apply(file, 1, adminId);
            }));
        }
        go.countDown();
        int ok = 0;
        int conflict = 0;
        for (Future<MasterDataImportService.Applied> r : results) {
            try {
                assertThat(r.get(30, TimeUnit.SECONDS).version()).isEqualTo(2);
                ok++;
            } catch (java.util.concurrent.ExecutionException e) {
                assertThat(e.getCause()).isInstanceOf(MasterDataVersionConflictException.class);
                conflict++;
            }
        }
        pool.shutdown();

        assertThat(ok).isEqualTo(1);
        assertThat(conflict).isEqualTo(n - 1);
        assertThat(storedVersions()).containsExactly(1L, 2L);
        assertThat(notices).hasSize(1);
    }

    @Test
    void If_Match가_지금_버전이_아니면_옛_버전이든_미래_버전이든_409이고_그대로다() {
        start(REAL_DIR);
        importService().apply(withComm("버전 2"), 1, adminId);
        notices.clear();

        for (long wrong : new long[] {0, 1, 3, 99}) {
            assertThatThrownBy(() -> importService().apply(withComm("틀린 버전 " + wrong), wrong, adminId))
                    .as("If-Match " + wrong)
                    .isInstanceOfSatisfying(MasterDataVersionConflictException.class,
                            e -> assertThat(e.currentVersion()).isEqualTo(2));
        }
        assertThat(storedVersions()).containsExactly(1L, 2L);
        assertThat(current().data().rows("agvs.json").getFirst()).containsEntry("comm", "버전 2");
        assertThat(notices).isEmpty();
    }

    @Test
    void 커밋_전인_같은_버전이_있으면_뒤_트랜잭션은_기다렸다가_충돌한다() throws Exception {
        start(REAL_DIR);
        JdbcMasterDataVersionStore store = (JdbcMasterDataVersionStore) app.getBean(MasterDataReader.class);
        PlatformTransactionManager tm = app.getBean(PlatformTransactionManager.class);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch inserted = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);

        Future<?> first = pool.submit(() -> new TransactionTemplate(tm).executeWithoutResult(s -> {
            store.apply(new MasterDataChange(1, changedReal(), java.time.Instant.now(), MasterDataSource.IMPORT, adminId, null));
            inserted.countDown();
            try {
                release.await(30, TimeUnit.SECONDS); // 커밋하지 않고 잡고 있다
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }));
        assertThat(inserted.await(30, TimeUnit.SECONDS)).isTrue();
        Future<Throwable> second = pool.submit(() -> {
            try {
                new TransactionTemplate(tm).executeWithoutResult(s ->
                        store.apply(new MasterDataChange(1, changedReal(), java.time.Instant.now(), MasterDataSource.IMPORT, adminId, null)));
                return null;
            } catch (Throwable t) {
                return t;
            }
        });
        Thread.sleep(500); // 두 번째가 PRIMARY KEY에서 기다리게 둔다
        assertThat(second.isDone()).as("앞 트랜잭션이 커밋할 때까지 기다린다").isFalse();
        release.countDown();
        first.get(30, TimeUnit.SECONDS);

        assertThat(second.get(30, TimeUnit.SECONDS)).isInstanceOf(MasterDataVersionConflictException.class);
        assertThat(storedVersions()).containsExactly(1L, 2L);
        pool.shutdown();
    }

    @Test
    void 저장소에서도_미래_버전은_넣지_않는다() {
        start(REAL_DIR);
        JdbcMasterDataVersionStore store = (JdbcMasterDataVersionStore) app.getBean(MasterDataReader.class);

        TransactionTemplate tx = new TransactionTemplate(app.getBean(PlatformTransactionManager.class));

        assertThatThrownBy(() -> tx.executeWithoutResult(s -> store.apply(
                new MasterDataChange(5, changedReal(), java.time.Instant.now(), MasterDataSource.IMPORT, adminId, null))))
                .isInstanceOf(MasterDataVersionConflictException.class);
        assertThat(storedVersions()).containsExactly(1L);
    }

    @Test
    void 저장소_apply를_트랜잭션_밖에서_부르면_PostgreSQL이_거부하고_아무것도_쓰지_않는다() {
        start(REAL_DIR);
        JdbcMasterDataVersionStore store = (JdbcMasterDataVersionStore) app.getBean(MasterDataReader.class);

        assertThatThrownBy(() -> store.apply(
                new MasterDataChange(1, changedReal(), java.time.Instant.now(), MasterDataSource.IMPORT, adminId, null)))
                .isInstanceOf(org.springframework.dao.DataAccessException.class)
                .hasMessageContaining("LOCK TABLE");
        assertThat(storedVersions()).containsExactly(1L);
    }

    /**
     * JDBC 경쟁 재현: tx1이 버전 2를 넣고 커밋 전이다. tx2는 버전 1과 같은 내용을 If-Match 1로 보낸다.
     * 잠금 없이 최신 버전을 읽으면 tx2는 커밋 전인 2를 못 보고 "버전 1과 같은 내용" → changed=false를 줄 수 있다.
     * 지금은 tx2가 표 잠금에서 기다렸다가, tx1 커밋 뒤 새로 읽은 버전 2로 판정해 409가 된다.
     * "기다리는 중"은 sleep이 아니라 pg_locks의 대기 행으로 확인한다.
     */
    @Test
    void 커밋_전_다른_반영이_있으면_같은_내용_요청도_잠금에서_기다렸다가_409다() throws Exception {
        start(REAL_DIR);
        JdbcMasterDataVersionStore store = (JdbcMasterDataVersionStore) app.getBean(MasterDataReader.class);
        PlatformTransactionManager tm = app.getBean(PlatformTransactionManager.class);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch inserted = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try {
            Future<?> first = pool.submit(() -> new TransactionTemplate(tm).executeWithoutResult(s -> {
                store.apply(new MasterDataChange(1, changedReal(), java.time.Instant.now(), MasterDataSource.IMPORT,
                        adminId, null));
                inserted.countDown();
                try {
                    release.await(30, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }));
            assertThat(inserted.await(30, TimeUnit.SECONDS)).isTrue();
            Future<Object> second = pool.submit(() -> {
                try {
                    return new TransactionTemplate(tm).execute(s -> store.apply(new MasterDataChange(1, real,
                            java.time.Instant.now(), MasterDataSource.IMPORT, adminId, null)));
                } catch (RuntimeException e) {
                    return e;
                }
            });
            waitUntilALockIsAwaited();
            assertThat(second.isDone()).as("tx1이 커밋할 때까지 잠금에서 기다린다").isFalse();
            release.countDown();
            first.get(30, TimeUnit.SECONDS);

            assertThat(second.get(30, TimeUnit.SECONDS)).isInstanceOfSatisfying(MasterDataVersionConflictException.class,
                    e -> assertThat(e.currentVersion()).isEqualTo(2));
            assertThat(storedVersions()).containsExactly(1L, 2L);
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    /** 다른 연결에서 master_data_version 잠금을 기다리는 행이 보일 때까지(최대 30초) */
    void waitUntilALockIsAwaited() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (System.nanoTime() < deadline) {
            Integer waiting = jdbc.queryForObject("SELECT count(*) FROM pg_locks WHERE NOT granted "
                    + "AND relation = 'master_data_version'::regclass", Integer.class);
            if (waiting != null && waiting > 0) {
                return;
            }
            Thread.sleep(20);
        }
        throw new AssertionError("30초 안에 잠금 대기가 생기지 않았다");
    }

    @Test
    void 지금과_같은_내용을_다시_보내면_changed_false이고_버전과_알림이_늘지_않는다() {
        start(REAL_DIR);

        MasterDataImportService.Applied same = importService().apply(exported, 1, adminId);
        assertThat(same.changed()).isFalse();
        assertThat(same.version()).isEqualTo(1);

        byte[] file = withComm("한 번만");
        assertThat(importService().apply(file, 1, adminId).changed()).isTrue();
        MasterDataImportService.Applied again = importService().apply(file, 2, adminId); // 새 버전으로 같은 파일
        assertThat(again.changed()).isFalse();
        assertThat(again.version()).isEqualTo(2);

        assertThat(storedVersions()).containsExactly(1L, 2L);
        assertThat(notices).hasSize(1);
    }

    @Test
    void 검증_실패는_아무것도_쓰지_않는다() {
        start(REAL_DIR);
        byte[] bad = XlsxTestFiles.editSheet(exported, "agvs.json", XlsxTestFiles.setText("D2", "ST-WAIT-X"));

        assertThat(importService().preview(bad).ok()).isFalse();
        assertThatThrownBy(() -> importService().apply(bad, 1, adminId))
                .isInstanceOf(MasterDataImportInvalidException.class);

        assertThat(storedVersions()).containsExactly(1L);
        assertThat(current().data().rows("agvs.json")).isEqualTo(real.rows("agvs.json"));
        assertThat(notices).isEmpty();
    }

    @Test
    void 바깥_트랜잭션이_롤백되면_새_버전도_알림도_없다() {
        start(REAL_DIR);
        TransactionTemplate outer = new TransactionTemplate(app.getBean(PlatformTransactionManager.class));

        outer.executeWithoutResult(status -> {
            assertThat(importService().apply(withComm("롤백됨"), 1, adminId).version()).isEqualTo(2);
            status.setRollbackOnly();
        });

        assertThat(storedVersions()).containsExactly(1L);
        assertThat(current().version()).isEqualTo(1);
        assertThat(current().data().rows("agvs.json")).isEqualTo(real.rows("agvs.json"));
        assertThat(notices).isEmpty();
        assertThat(auditLogs()).isEmpty();
        // 롤백 뒤에도 같은 If-Match로 다시 반영할 수 있다
        assertThat(importService().apply(withComm("다시"), 1, adminId).version()).isEqualTo(2);
        assertThat(notices).hasSize(1);
        assertThat(auditLogs()).singleElement().satisfies(log -> assertThat(log.version()).isEqualTo(2));
    }

    @Test
    void 행_변경_버전이_롤백되면_감사_상세도_같이_롤백된다() {
        start(REAL_DIR);
        JdbcMasterDataVersionStore store = (JdbcMasterDataVersionStore) app.getBean(MasterDataReader.class);
        TransactionTemplate outer = new TransactionTemplate(app.getBean(PlatformTransactionManager.class));

        outer.executeWithoutResult(status -> {
            MasterDataVersionStore.Applied result = store.apply(new MasterDataChange(1, changedReal(),
                    Instant.parse("2026-11-17T01:02:03Z"), MasterDataSource.EDIT, adminId, null,
                    new MasterDataChange.RowAudit("MASTER_DATA_ROW_DELETE", "equipment", "IN-EQ1")));
            assertThat(result.version().version()).isEqualTo(2);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM master_data_audit_detail", Integer.class)).isEqualTo(1);
            status.setRollbackOnly();
        });

        assertThat(storedVersions()).containsExactly(1L);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM master_data_audit_detail", Integer.class)).isZero();
        assertThat(auditLogs()).isEmpty();
    }

    @Test
    void 감사_상세_INSERT가_실패하면_기준정보_버전도_같이_롤백된다() {
        start(REAL_DIR);
        JdbcMasterDataVersionStore store = (JdbcMasterDataVersionStore) app.getBean(MasterDataReader.class);
        TransactionTemplate tx = new TransactionTemplate(app.getBean(PlatformTransactionManager.class));

        assertThatThrownBy(() -> tx.executeWithoutResult(status -> store.apply(new MasterDataChange(1, changedReal(),
                Instant.parse("2026-11-17T01:02:03Z"), MasterDataSource.EDIT, adminId, null,
                new MasterDataChange.RowAudit("NOT_ALLOWED", "equipment", "IN-EQ1")))))
                .isInstanceOf(DataIntegrityViolationException.class);

        assertThat(storedVersions()).containsExactly(1L);
        assertThat(current().version()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM master_data_audit_detail", Integer.class)).isZero();
        assertThat(auditLogs()).isEmpty();
    }

    @Test
    void 검증_dry_run은_읽기만_한다() {
        start(REAL_DIR);

        MasterDataImportService.Preview preview = importService().preview(withComm("미리보기만"));

        assertThat(preview.ok()).isTrue();
        assertThat(preview.currentVersion()).isEqualTo(1);
        assertThat(storedVersions()).containsExactly(1L);
        assertThat(current().data().rows("agvs.json")).isEqualTo(real.rows("agvs.json"));
        assertThat(notices).isEmpty();
    }
}
