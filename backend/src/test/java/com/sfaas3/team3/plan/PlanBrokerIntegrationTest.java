package com.sfaas3.team3.plan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sfaas3.team3.plan.domain.PlanLine;
import com.sfaas3.team3.plan.domain.Priority;
import com.sfaas3.team3.plan.domain.ValidatedPlan;
import com.sfaas3.team3.plan.dto.PlanListResponse;
import com.sfaas3.team3.plan.dto.PlanResponse;
import com.sfaas3.team3.plan.dto.PlanUploadResponse;
import com.sfaas3.team3.plan.mqtt.MessagePublisher;
import com.sfaas3.team3.plan.mqtt.PahoMessagePublisher;
import com.sfaas3.team3.plan.repository.JdbcPlanRepository;
import com.sfaas3.team3.plan.repository.PlanRepository;
import com.sfaas3.team3.plan.service.PlanAlreadyReleasedException;
import com.sfaas3.team3.plan.service.PlanQueryService;
import com.sfaas3.team3.plan.service.PlanReleaseService;
import com.sfaas3.team3.plan.service.PlanSaveResult;
import com.sfaas3.team3.plan.service.PlanStoreService;
import com.sfaas3.team3.tracking.support.TrackingDb;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.eclipse.paho.client.mqttv3.MqttClient;
import org.eclipse.paho.client.mqttv3.MqttConnectOptions;
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * T3-11 17:30 통합 시험의 사전 실행 하네스 (docs/plan/T3-11-plan-it.md §4).
 * 컨트롤러·CSV 검증기가 합쳐지기 전에, 저장·목록·발행 서비스 + 일회용 PostgreSQL 17 + 실제 브로커로
 * plan/released를 보내 FMS가 받게 한다. HTTP·CSV 검증은 확인하지 않는다(합친 뒤 HTTP 절차로 대신한다).
 *
 * <p>T3_IT_MQTT_URL이 있을 때만 돈다. 팀 브로커(1883)에 보내면 retained 계획을 덮어쓰므로 격리 브로커를 쓴다.
 * <pre>
 * T3_IT_MQTT_URL=tcp://localhost:1884 ./gradlew test --tests '*PlanBrokerIntegrationTest'
 * </pre>
 * 결과(응답·실제 메시지)는 build/plan-it/에 쓴다.
 */
@EnabledIfEnvironmentVariable(named = "T3_IT_MQTT_URL", matches = ".+")
class PlanBrokerIntegrationTest {

    static final Path OK_CSV = Path.of("../docs/design/fixtures/plan/plan-it-ok.csv");
    static final Path OUT = Path.of("build/plan-it");
    static final String TOPIC = PlanReleaseService.TOPIC;

    final JsonMapper json = JsonMapper.builder().build();

    @Test
    void 저장_목록_발행_retained_재발행409() throws Exception {
        String brokerUrl = System.getenv("T3_IT_MQTT_URL");
        if (brokerUrl.contains(":1883")) {
            throw new IllegalStateException("팀 브로커(1883)의 retained 계획을 덮어쓴다. 격리 브로커를 쓴다.");
        }
        Files.createDirectories(OUT);
        byte[] file = Files.readAllBytes(OK_CSV);
        ValidatedPlan plan = parseOkCsv(new String(file, StandardCharsets.UTF_8));

        try (PostgreSQLContainer pg = TrackingDb.container()) {
            pg.start();
            JdbcTemplate jdbc = TrackingDb.migrate(pg);
            DataSource ds = jdbc.getDataSource();
            try (Connection c = ds.getConnection()) {
                ScriptUtils.executeSqlScript(c, new FileSystemResource(Path.of("../docs/design/plan-schema.sql")));
            }
            Tx.dataSource = ds;

            try (PahoMessagePublisher publisher = new PahoMessagePublisher(brokerUrl, "ontrack-pub-it",
                    Duration.ofSeconds(5));
                    var ctx = new AnnotationConfigApplicationContext()) {
                publisher.start();
                waitConnected(publisher);
                ctx.register(Tx.class);
                ctx.registerBean(JdbcTemplate.class, () -> new JdbcTemplate(ds));
                ctx.registerBean(PlanRepository.class, () -> new JdbcPlanRepository(ctx.getBean(JdbcTemplate.class)));
                ctx.registerBean(MessagePublisher.class, () -> publisher);
                ctx.registerBean(PlanStoreService.class);
                ctx.registerBean(PlanQueryService.class);
                ctx.registerBean(PlanReleaseService.class, () -> new PlanReleaseService(
                        ctx.getBean(PlanRepository.class), publisher, Clock.systemUTC()));
                ctx.refresh();

                PlanStoreService store = ctx.getBean(PlanStoreService.class);
                PlanQueryService query = ctx.getBean(PlanQueryService.class);
                PlanReleaseService release = ctx.getBean(PlanReleaseService.class);

                // 1) 업로드(저장) 두 번 → 계획 한 건, 두 번째는 duplicate
                PlanSaveResult first = store.save(file, plan, null);
                PlanSaveResult again = store.save(file, plan, null);
                write("1-upload.json", PlanUploadResponse.from(first.plan(), first.duplicate()));
                write("2-upload-again.json", PlanUploadResponse.from(again.plan(), again.duplicate()));
                assertThat(first.duplicate()).isFalse();
                assertThat(again.duplicate()).isTrue();

                // 2) 목록
                PlanListResponse list = query.list();
                write("3-list.json", list);
                assertThat(list.total()).isEqualTo(1);

                // 3) 발행 (실제 브로커, retained·QoS 1, PUBACK 확인)
                PlanResponse released = release.release(plan.planId(), null);
                write("4-release.json", released);

                // 4) 같은 계획 재발행 → 409(서비스 예외)
                assertThatThrownBy(() -> release.release(plan.planId(), null))
                        .isInstanceOf(PlanAlreadyReleasedException.class);
                Files.writeString(OUT.resolve("5-release-again.txt"),
                        "PlanAlreadyReleasedException → 409 CONFLICT (컨트롤러 매핑 후)\n");
            }
        }

        // 5) retained: 새 client_id, 새 세션(cleanSession=true)으로 구독. 다시 발행하지 않는다
        String clientId = "it-retained-check-" + System.currentTimeMillis();
        BlockingQueue<String[]> got = new LinkedBlockingQueue<>();
        MqttClient late = new MqttClient(brokerUrl, clientId, new MemoryPersistence());
        MqttConnectOptions options = new MqttConnectOptions();
        options.setCleanSession(true);
        late.connect(options);
        late.subscribe(TOPIC, 1, (t, m) -> got.add(new String[] {String.valueOf(m.isRetained()),
                new String(m.getPayload(), StandardCharsets.UTF_8)}));
        String[] retained = got.poll(10, TimeUnit.SECONDS);
        late.disconnect();
        late.close();
        assertThat(retained).as("retained 메시지를 받지 못함").isNotNull();
        Files.writeString(OUT.resolve("6-retained.txt"),
                "client_id=" + clientId + " cleanSession=true retained=" + retained[0] + "\n" + retained[1] + "\n");
        Files.writeString(OUT.resolve("plan-released-actual.json"), retained[1] + "\n");
        JsonNode msg = json.readTree(retained[1]);
        assertThat(retained[0]).isEqualTo("true");
        assertThat(msg.get("plan_id").asString()).isEqualTo(plan.planId());
    }

    /** 정상 CSV 전용 최소 읽기(따옴표·빈 줄 없음). 실제 검증은 CSV 검증기가 한다 */
    static ValidatedPlan parseOkCsv(String text) {
        String[] lines = text.strip().split("\n");
        assertThat(lines[0]).isEqualTo("plan_id,seq,spec,qty,planned_start,priority,note");
        List<PlanLine> out = new ArrayList<>();
        String planId = null;
        for (int i = 1; i < lines.length; i++) {
            String[] c = lines[i].split(",", -1);
            planId = c[0];
            out.add(new PlanLine(i + 1, Integer.parseInt(c[1]), c[2], Integer.parseInt(c[3]),
                    c[4].isEmpty() ? null : LocalTime.parse(c[4]), Priority.fromCsv(c[5]).orElseThrow(), c[6]));
        }
        return new ValidatedPlan(planId, out);
    }

    void write(String name, Object body) throws Exception {
        Files.writeString(OUT.resolve(name), json.writeValueAsString(body) + "\n");
    }

    static void waitConnected(PahoMessagePublisher p) throws InterruptedException {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (!p.isConnected() && System.nanoTime() < until) {
            Thread.sleep(100);
        }
        assertThat(p.isConnected()).as("브로커 연결").isTrue();
    }

    @Configuration
    @EnableTransactionManagement
    static class Tx {
        static DataSource dataSource;

        @Bean
        PlatformTransactionManager transactionManager() {
            return new DataSourceTransactionManager(dataSource);
        }
    }
}
