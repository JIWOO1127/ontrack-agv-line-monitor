package com.sfaas3.team3.tracking;

import static com.sfaas3.team3.tracking.support.TrackingDb.count;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.awaitility.Awaitility.await;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.sfaas3.team3.tracking.domain.EquipState;
import com.sfaas3.team3.tracking.domain.LineCondition;
import com.sfaas3.team3.tracking.mqtt.MessageSubscriber;
import com.sfaas3.team3.tracking.service.StateFlusher;
import com.sfaas3.team3.tracking.service.TrackingService;
import com.sfaas3.team3.tracking.support.Messages;
import com.sfaas3.team3.tracking.support.Messages.Msg;
import com.sfaas3.team3.tracking.support.RequiresDocker;
import com.sfaas3.team3.tracking.support.TrackingDb;
import java.sql.SQLTransientConnectionException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.CannotCreateTransactionException;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * #29 (계획 PR2 2-d, D33 가정 확인): 앱 전체를 batch 모드로 띄운 뒤 PostgreSQL 컨테이너를 꺼도
 * 상태 처리(handleState)와 끊김 판정(markCommLost)은 계속된다. 커넥션을 빌리지 않기 때문이다.
 * 같은 때 @Transactional 입구(handle)는 본문에 들어가기 전에 실패한다 = 트랜잭션은 시작할 때 커넥션을 빌린다.
 * 단, 풀이 "DB 가 꺼졌다"를 안 뒤의 이야기다. 끈 직후에는 풀에 남은 커넥션을 받아, SQL 을 보내기 전에는 실패하지 않는다.
 * 저장기가 이때 받는 예외도 적어 둔다(#27 안전장치의 "일시·연결 오류" 판정의 근거). 그래서 WARN 간격을 1로 둔다.
 *
 * <p>DB 를 "끈" 경우만 본다(연결 거부). 응답 없이 멈춘 경우(컨테이너 pause)는 보지 않았다.
 */
@SpringBootTest
@Testcontainers
@RequiresDocker
@DirtiesContext // 이 테스트가 DB 를 끈다
@Import(StateBatchDbDownSpringTest.FakeConfig.class)
class StateBatchDbDownSpringTest {

    private static final String EQUIP = "S1-PLC1";
    private static final String ZONE = "BF";

    @Container
    static final PostgreSQLContainer PG = TrackingDb.container();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", PG::getJdbcUrl);
        registry.add("spring.datasource.username", PG::getUsername);
        registry.add("spring.datasource.password", PG::getPassword);
        registry.add("spring.datasource.hikari.connection-timeout", () -> "500"); // DB 가 꺼졌을 때 오래 기다리지 않게
        registry.add("spring.datasource.hikari.validation-timeout", () -> "250");
        registry.add("spring.flyway.enabled", () -> "true");
        registry.add("ontrack.tracking.enabled", () -> "true");
        registry.add("ontrack.tracking.state-write-mode", () -> "batch");
        registry.add("ontrack.tracking.state-flush-interval", () -> "200ms");
        registry.add("ontrack.tracking.state-flush-warn-every", () -> "1"); // 실패마다 WARN: 오는 예외를 모두 본다
    }

    @Autowired
    FakeSubscriber subscriber;

    @Autowired
    TrackingService service;

    @Autowired
    TestClock clock;

    @Autowired
    JdbcTemplate jdbc;

    @Test
    void DB를_꺼도_batch_의_상태_처리와_끊김_판정은_계속된다() {
        Logger flusherLog = (Logger) LoggerFactory.getLogger(StateFlusher.class);
        ListAppender<ILoggingEvent> logs = new ListAppender<>();
        logs.start();
        flusherLog.addAppender(logs);
        Messages msg = new Messages(clock);
        try {
            // ① DB 가 살아 있을 때: 주기 저장이 DB 까지 간다(설정 → 저장 스레드 연결 확인)
            subscriber.deliver(msg.equipStatus(EQUIP, "RUN"));
            subscriber.deliver(msg.lineStatus(ZONE, "RUN", 1, 2));
            await().atMost(Duration.ofSeconds(5)).until(() -> count(jdbc, "equipment_state") == 1
                    && count(jdbc, "line_state") == 1);

            PG.stop(); // ② DB 를 끈다

            // ③ 상태 처리는 계속된다: 예외 없이 메모리에 반영된다
            subscriber.deliver(msg.equipStatus(EQUIP, "STOP"));
            assertThat(service.equipment(EQUIP).orElseThrow().state()).isEqualTo(EquipState.STOP);

            // ④ 끊김 판정도 계속된다: 판정 시간만큼 조용하면 1초 타이머가 끊김으로 바꾼다
            clock.advance(service.masterData().commLostAfter().plusSeconds(1));
            await().atMost(Duration.ofSeconds(5)).until(
                    () -> service.equipment(EQUIP).orElseThrow().state() == EquipState.COMM_LOST
                            && service.line(ZONE).orElseThrow().state() == LineCondition.COMM_LOST);

            // ⑤ 저장기는 실패마다 WARN 을 남기고 되돌린다. 풀이 DB 가 꺼진 것을 안 뒤에는 커넥션을 빌리지 못한다
            await().atMost(Duration.ofSeconds(10)).until(() -> warns(logs).stream()
                    .anyMatch(w -> w.contains("cause=org.springframework.transaction.CannotCreateTransactionException")));
            List<String> warns = warns(logs);
            System.out.println("DB_DOWN_FLUSH_CAUSES " + warns.stream()
                    .map(w -> w.substring(w.indexOf(" type="), w.indexOf(" pending_keys=")) + " " + w.substring(
                            w.indexOf("cause="), Math.min(w.length(), w.indexOf("cause=") + 160))).distinct().toList());
            assertThat(warns).as("IngestStats.classify 로는 모두 OTHER 다").allMatch(w -> w.contains(" type=OTHER "));
            assertThat(service.pendingStateKeys()).as("저장하지 못한 것은 남아 있다").isGreaterThanOrEqualTo(2);

            // ⑥ 이때 @Transactional 입구는 본문 전에 실패한다(트랜잭션 시작 = 커넥션 빌리기). batch 입구는 그대로 된다
            Msg next = msg.lineStatus(ZONE, "RUN", 2, 2);
            Throwable viaHandle = catchThrowable(() -> service.handle(next.topic(), next.json()));
            assertThat(viaHandle).isInstanceOf(CannotCreateTransactionException.class)
                    .hasCauseInstanceOf(SQLTransientConnectionException.class); // Hikari: 시간 안에 커넥션을 못 줌
            assertThat(service.line(ZONE).orElseThrow().state()).as("본문이 돌지 않았다")
                    .isEqualTo(LineCondition.COMM_LOST);
            subscriber.deliver(next); // Runner → handleState
            assertThat(service.line(ZONE).orElseThrow().state()).isEqualTo(LineCondition.RUN);
        } finally {
            flusherLog.detachAppender(logs);
        }
    }

    private static List<String> warns(ListAppender<ILoggingEvent> logs) {
        return List.copyOf(logs.list).stream().filter(e -> e.getLevel() == Level.WARN)
                .map(ILoggingEvent::getFormattedMessage).filter(m -> m.startsWith("상태 묶음 저장 실패")).toList();
    }

    /** 타이머 스레드와 같이 읽으므로 AtomicReference (support.MutableClock 은 한 스레드용이다) */
    static final class TestClock extends Clock {
        private final AtomicReference<Instant> now = new AtomicReference<>(Instant.now());

        void advance(Duration duration) {
            now.updateAndGet(t -> t.plus(duration));
        }

        @Override
        public Instant instant() {
            return now.get();
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            throw new UnsupportedOperationException("테스트에서는 쓰지 않는다");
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
        TestClock testClock() {
            return new TestClock();
        }
    }
}
