package com.sfaas3.team3.tracking;

import static com.sfaas3.team3.tracking.support.TrackingDb.count;
import static org.assertj.core.api.Assertions.assertThat;

import com.sfaas3.team3.tracking.mqtt.MessageSubscriber;
import com.sfaas3.team3.tracking.support.Messages;
import com.sfaas3.team3.tracking.support.Messages.Msg;
import com.sfaas3.team3.tracking.support.RequiresDocker;
import com.sfaas3.team3.tracking.support.TrackingDb;
import java.time.Clock;
import java.util.List;
import java.util.function.BiConsumer;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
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
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * #29 (계획 PR2 2-d, D38): 앱 전체를 batch 모드로 띄우고, 메시지를 넣은 뒤 컨텍스트를 닫으면 DB 에 마지막 값이 있다.
 * 저장 주기를 1시간으로 두어 DB 로 가는 길이 종료 저장 하나뿐이게 했다. 그래서 이 테스트가 통과하면
 * "Spring 이 TrackingRunner.stop 을 DataSource 를 닫기 전에 부른다"(계획의 확인 필요)도 함께 확인된다:
 * DataSource 가 먼저 닫혔다면 종료 저장이 실패해 행이 없다.
 *
 * <p>컨텍스트는 테스트 틀이 닫게 한다(@DirtiesContext, 테스트 메서드마다). 직접 닫으면 틀이 닫힌 컨텍스트를 다시 쓰려다
 * 실패한다. 그래서 ① 넣고 → (틀이 닫음) → ② 새 컨텍스트에서 DB 를 보는 두 단계로 나눴다.
 */
@SpringBootTest
@Testcontainers
@RequiresDocker
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@Import(StateBatchShutdownSpringTest.FakeSubscriberConfig.class)
class StateBatchShutdownSpringTest {

    @Container
    static final PostgreSQLContainer PG = TrackingDb.container();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", PG::getJdbcUrl);
        registry.add("spring.datasource.username", PG::getUsername);
        registry.add("spring.datasource.password", PG::getPassword);
        registry.add("spring.flyway.enabled", () -> "true");
        registry.add("ontrack.tracking.enabled", () -> "true");
        registry.add("ontrack.tracking.state-write-mode", () -> "batch");
        registry.add("ontrack.tracking.state-flush-interval", () -> "1h"); // 주기 저장이 돌지 않게
    }

    @Autowired
    FakeSubscriber subscriber;

    @Autowired
    JdbcTemplate jdbc;

    @Test
    @Order(1)
    void 일_batch_로_받은_상태는_받을_때_저장하지_않는다() {
        Messages msg = new Messages(Clock.systemUTC());
        subscriber.deliver(msg.equipStatus("S1-PLC1", "RUN"));
        subscriber.deliver(msg.equipStatus("S1-PLC1", "STOP"));
        subscriber.deliver(msg.lineStatus("BF", "RUN", 1, 2));
        subscriber.deliver(msg.agvState("AGV-B01", 1));
        assertThat(count(jdbc, "equipment_state") + count(jdbc, "line_state") + count(jdbc, "agv_state"))
                .as("batch: 받을 때는 저장하지 않는다").isZero();
        // 이 메서드가 끝나면 틀이 컨텍스트를 닫는다: Spring 이 SmartLifecycle.stop → (그 뒤) DataSource 닫기
    }

    @Test
    @Order(2)
    void 이_앞_컨텍스트가_닫힐_때_마지막_값을_DB에_저장했다() {
        // 새 컨텍스트(새 커넥션 풀)다. 여기서는 아무것도 넣지 않았으므로 행은 앞 컨텍스트의 종료 저장이 쓴 것이다
        assertThat(jdbc.queryForObject("SELECT state FROM equipment_state WHERE equip_id = 'S1-PLC1'", String.class))
                .isEqualTo("STOP");
        assertThat(count(jdbc, "line_state")).isEqualTo(1);
        assertThat(count(jdbc, "agv_state")).isEqualTo(1);
        assertThat(count(jdbc, "equipment_event")).as("RUN→STOP 이력도 같은 묶음").isGreaterThanOrEqualTo(1);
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
    static class FakeSubscriberConfig {

        @Bean
        @Primary
        FakeSubscriber fakeSubscriber() {
            return new FakeSubscriber();
        }
    }
}
