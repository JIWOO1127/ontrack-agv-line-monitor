package com.sfaas3.team3.tracking;

import static com.sfaas3.team3.tracking.support.TrackingDb.count;
import static org.assertj.core.api.Assertions.assertThat;

import com.sfaas3.team3.tracking.mqtt.MessageSubscriber;
import com.sfaas3.team3.tracking.support.Messages;
import com.sfaas3.team3.tracking.support.Messages.Msg;
import com.sfaas3.team3.tracking.support.TrackingDb;
import java.time.Clock;
import java.util.List;
import java.util.function.BiConsumer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import com.sfaas3.team3.tracking.support.RequiresDocker;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * 구독 연결: 앱 전체를 띄우고(Flyway V1·V2 반영 → 복구 → 구독), 가짜 구독기로 fixture를 넣으면 DB까지 간다.
 * 브로커 없이 MessageSubscriber만 가짜로 바꾼다 (AGENTS.md §5 외부 연결은 인터페이스 뒤).
 */
@SpringBootTest
@Testcontainers
@RequiresDocker
@Import(TrackingSubscriptionTest.FakeSubscriberConfig.class)
class TrackingSubscriptionTest {

    private static final String BODY = "PV5-261116-0001";

    @Container
    static final PostgreSQLContainer PG = TrackingDb.container();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", PG::getJdbcUrl);
        registry.add("spring.datasource.username", PG::getUsername);
        registry.add("spring.datasource.password", PG::getPassword);
        // 테스트 기본값(src/test/resources/application.properties)으로 꺼 둔 것을 이 테스트에서만 켠다
        registry.add("spring.flyway.enabled", () -> "true");
        registry.add("ontrack.tracking.enabled", () -> "true");
    }

    @Autowired
    FakeSubscriber subscriber;

    @Autowired
    JdbcTemplate jdbc;

    @Test
    void 앱이_뜨면_Flyway가_V1부터_V11까지_반영한다() { // V3: M9 경보(T3-19), V4: 투입 계획(T3-11), V5: FMS task(T3-26)
        // V6: 설비 이벤트(T3-47), V7: 기준정보 버전·감사 상세(T3-24), V8: FMS 키트 공급 kit_code·qty(T3-79)
        // V9: AGV 진행 없음 경보(T3-75), V10: 여유시간 이력(T3-100)
        assertThat(jdbc.queryForList(
                "SELECT version FROM flyway_schema_history WHERE success ORDER BY installed_rank", String.class))
                .containsExactly("1", "2", "3", "4", "5", "6", "7", "8", "9", "10", "11");
    }

    @Test
    void M8이_받는_토픽_8종을_구독한다() { // FMS 2종은 T3-26, 설비 event·data는 T3-47
        assertThat(subscriber.topics).containsExactlyInAnyOrder(
                "ontrack/v1/equip/+/status",
                "ontrack/v1/equip/+/event",
                "ontrack/v1/equip/+/data",
                "ontrack/v1/line/+/status",
                "ontrack/v1/vehicle/event",
                "uagv/v2/ontrack/+/state",
                "ontrack/v1/fms/task",
                "ontrack/v1/fms/assignment");
    }

    @Test
    void 구독기로_fixture를_넣으면_저장까지_간다() {
        TrackingDb.clear(jdbc);
        Messages msg = new Messages(Clock.systemUTC()); // fixture에 지금 시각·새 msg_id를 넣는다

        subscriber.deliver(msg.register(BODY, "CARGO"));
        subscriber.deliver(msg.step(BODY, "M1", "ARRIVE"));
        subscriber.deliver(msg.equipStatus("S1-PLC1", "RUN"));
        subscriber.deliver(msg.lineStatus("BF", "RUN", 1, 2));
        subscriber.deliver(msg.agvState("AGV-B01", 1));

        assertThat(count(jdbc, "work_order")).isEqualTo(1);
        assertThat(count(jdbc, "work_order_event")).isEqualTo(2);
        assertThat(count(jdbc, "work_order_step")).isEqualTo(1);
        assertThat(count(jdbc, "equipment_state")).isEqualTo(1);
        assertThat(count(jdbc, "line_state")).isEqualTo(1);
        assertThat(count(jdbc, "agv_state")).isEqualTo(1);
    }

    /** 브로커 대신 테스트가 직접 메시지를 넣는다. 받은 쪽(handler)은 운영과 같은 TrackingService다 */
    static class FakeSubscriber implements MessageSubscriber {

        private List<String> topics = List.of();
        private BiConsumer<String, String> handler;

        @Override
        public void subscribe(List<String> topicFilters, BiConsumer<String, String> handler) {
            this.topics = List.copyOf(topicFilters);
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
