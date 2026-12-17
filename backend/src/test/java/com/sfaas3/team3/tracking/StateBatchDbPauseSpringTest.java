package com.sfaas3.team3.tracking;

import static com.sfaas3.team3.tracking.support.TrackingDb.count;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.sfaas3.team3.tracking.domain.EquipState;
import com.sfaas3.team3.tracking.domain.EquipmentEvent;
import com.sfaas3.team3.tracking.mqtt.MessageSubscriber;
import com.sfaas3.team3.tracking.repository.JdbcTrackingRepository;
import com.sfaas3.team3.tracking.service.StateFlusher;
import com.sfaas3.team3.tracking.service.TrackingService;
import com.sfaas3.team3.tracking.support.Messages;
import com.sfaas3.team3.tracking.support.Messages.Msg;
import com.sfaas3.team3.tracking.support.RequiresDocker;
import com.sfaas3.team3.tracking.support.TrackingDb;
import java.sql.Connection;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * #32: 앱 전체를 batch 모드로 띄운 뒤, 저장기가 쓰는 도중에 DB 가 응답 없이 멈춘다(컨테이너 pause).
 * 저장이 application.yml 의 DB 응답 제한(5초) 안에 실패로 돌아오고, DB 가 풀리면 손대지 않아도 밀린 이력까지 저장된다.
 *
 * <p>DB 가 꺼진 경우(연결 거부)는 StateBatchDbDownSpringTest 가 본다.
 */
@SpringBootTest
@Testcontainers
@RequiresDocker
@DirtiesContext // 이 테스트가 DB 를 멈춘다
@Import(StateBatchDbPauseSpringTest.FakeConfig.class)
class StateBatchDbPauseSpringTest {

    private static final String EQUIP = "S1-PLC1";
    /** 시계는 멈춰 두고 메시지마다 조금만 민다. 실제 시계면 멈춘 5초 동안 통신 끊김 이력이 끼어든다 */
    private static final Duration STEP = Duration.ofMillis(10);

    @Container
    static final PostgreSQLContainer PG = TrackingDb.container();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", PG::getJdbcUrl);
        registry.add("spring.datasource.username", PG::getUsername);
        registry.add("spring.datasource.password", PG::getPassword);
        registry.add("spring.datasource.hikari.connection-timeout", () -> "500"); // 끊긴 뒤의 실패를 여러 번 빨리 보려고
        registry.add("spring.datasource.hikari.validation-timeout", () -> "250");
        registry.add("spring.flyway.enabled", () -> "true");
        registry.add("ontrack.tracking.enabled", () -> "true");
        registry.add("ontrack.tracking.state-write-mode", () -> "batch");
        registry.add("ontrack.tracking.state-flush-interval", () -> "200ms");
        registry.add("ontrack.tracking.state-flush-warn-every", () -> "1"); // 실패마다 WARN
    }

    @Autowired
    FakeSubscriber subscriber;

    @Autowired
    TrackingService service;

    @Autowired
    HookRepository repository;

    @Autowired
    StateBatchDbDownSpringTest.TestClock clock;

    @Autowired
    JdbcTemplate jdbc;

    @Test
    void 쓰는_중에_DB가_멈추면_5초_제한으로_실패하고_풀리면_밀린_이력까지_저장한다() {
        // ① 설정이 실제 커넥션까지 간다
        assertThat(jdbc.execute((ConnectionCallback<Integer>) Connection::getNetworkTimeout)).isEqualTo(5_000);

        Logger flusherLog = (Logger) LoggerFactory.getLogger(StateFlusher.class);
        ListAppender<ILoggingEvent> logs = new ListAppender<>();
        logs.start();
        flusherLog.addAppender(logs);
        Messages msg = new Messages(clock);
        AtomicLong pausedAt = new AtomicLong();
        try {
            subscriber.deliver(msg.equipStatus(EQUIP, "RUN"));
            await().atMost(Duration.ofSeconds(5)).until(() -> count(jdbc, "equipment_event") == 1);

            // ② 트랜잭션을 열고 이력을 쓰기 직전에 저장 스레드가 DB 를 멈춘다
            repository.beforeEvents.set(() -> {
                pausedAt.set(System.currentTimeMillis());
                PG.getDockerClient().pauseContainerCmd(PG.getContainerId()).exec();
            });
            clock.advance(STEP);
            subscriber.deliver(msg.equipStatus(EQUIP, "STOP"));

            // ③ 그 저장이 실패로 돌아온다. 제한 5초 + 여유 1초 (docs/measure/32-criteria.md 기준 1)
            await().atMost(Duration.ofSeconds(15)).until(() -> !warns(logs, "상태 묶음 저장 실패").isEmpty());
            assertThat(warns(logs, "상태 묶음 저장 실패").getFirst().getTimeStamp() - pausedAt.get())
                    .as("멈춘 때부터 첫 실패까지(ms)").isBetween(4_000L, 6_000L);

            // ④ 멈춘 동안에도 상태는 받는다. 실패가 이어져도 연결 문제로 보므로 안전장치(연속 3번)는 돌지 않는다
            for (String state : List.of("RUN", "IDLE", "RUN")) {
                clock.advance(STEP);
                subscriber.deliver(msg.equipStatus(EQUIP, state));
            }
            assertThat(service.equipment(EQUIP).orElseThrow().state()).isEqualTo(EquipState.RUN);
            await().atMost(Duration.ofSeconds(15)).until(() -> warns(logs, "상태 묶음 저장 실패").size() >= 5);
            assertThat(warns(logs, "안전장치")).isEmpty();
            assertThat(service.pendingStateEvents()).as("저장하지 못한 이력은 남아 있다").isEqualTo(4);

            // ⑤ DB 가 풀리면 손대지 않아도 밀린 이력까지 저장된다: RUN, STOP, RUN, IDLE, RUN
            PG.getDockerClient().unpauseContainerCmd(PG.getContainerId()).exec();
            pausedAt.set(0);
            await().atMost(Duration.ofSeconds(15)).until(() -> service.pendingStateEvents() == 0);
            await().atMost(Duration.ofSeconds(5)).until(() -> count(jdbc, "equipment_event") == 5);
            assertThat(jdbc.queryForList("SELECT to_state FROM equipment_event ORDER BY at, id", String.class))
                    .containsExactly("RUN", "STOP", "RUN", "IDLE", "RUN");
            assertThat(jdbc.queryForObject("SELECT state FROM equipment_state WHERE equip_id = ?", String.class, EQUIP))
                    .isEqualTo("RUN");
            assertThat(service.stateEventsDropped()).isZero();
        } finally {
            flusherLog.detachAppender(logs);
            if (pausedAt.get() != 0) { // 중간에 실패해도 풀어 둔다. 안 그러면 컨텍스트를 닫을 때 멈춘 DB 를 기다린다
                PG.getDockerClient().unpauseContainerCmd(PG.getContainerId()).exec();
            }
        }
    }

    private static List<ILoggingEvent> warns(ListAppender<ILoggingEvent> logs, String prefix) {
        return List.copyOf(logs.list).stream().filter(e -> e.getLevel() == Level.WARN)
                .filter(e -> e.getFormattedMessage().startsWith(prefix)).toList();
    }

    /** 이력을 쓰기 직전에 한 번 끼어든다. 매번 같은 위치에서 멈추게 하려고 */
    static class HookRepository extends JdbcTrackingRepository {
        final AtomicReference<Runnable> beforeEvents = new AtomicReference<>();

        HookRepository(JdbcTemplate jdbc) {
            super(jdbc);
        }

        @Override
        public void saveEquipmentEvents(List<EquipmentEvent> events) {
            Runnable hook = beforeEvents.getAndSet(null);
            if (hook != null) {
                hook.run();
            }
            super.saveEquipmentEvents(events);
        }
    }

    static class FakeSubscriber implements MessageSubscriber {
        private volatile BiConsumer<String, String> handler;

        @Override
        public void subscribe(List<String> topicFilters, BiConsumer<String, String> handler) {
            this.handler = handler;
        }

        void deliver(Msg m) {
            handler.accept(m.topic(), m.json());
        }

        @Override
        public void close() {
        }
    }

    @TestConfiguration
    static class FakeConfig {

        @Bean
        @Primary
        FakeSubscriber fakeSubscriber() {
            return new FakeSubscriber();
        }

        @Bean
        @Primary
        HookRepository hookRepository(JdbcTemplate jdbc) {
            return new HookRepository(jdbc);
        }

        @Bean
        @Primary
        StateBatchDbDownSpringTest.TestClock testClock() {
            return new StateBatchDbDownSpringTest.TestClock();
        }
    }
}
