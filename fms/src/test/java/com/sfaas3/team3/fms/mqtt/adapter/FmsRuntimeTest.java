package com.sfaas3.team3.fms.mqtt.adapter;

import static com.sfaas3.team3.fms.mqtt.BrokerSupport.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sfaas3.team3.fms.FmsApplication;
import com.sfaas3.team3.fms.mqtt.BrokerSupport;
import com.sfaas3.team3.fms.mqtt.Topics;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 실제 조립(기준정보 JSON → 도메인 → Paho → tick)을 실제 MQTT 브로커로 검증한다.
 * 브로커: 기본 임베디드 Moquette(<b>Mosquitto·Docker 아님</b>), 환경변수 FMS_MQTT_URL 이 있으면 그 브로커.
 * AGV 시뮬레이터·OnTrack·설비 DAS 는 가짜(테스트가 대신 발행)다.
 */
class FmsRuntimeTest {
    static final JsonMapper JSON = JsonMapper.builder().build();
    static final Path MASTER = Path.of("..", "docs", "design", "master-data");
    static BrokerSupport broker;

    @BeforeAll
    static void start() throws Exception {
        broker = BrokerSupport.start();
        System.out.println("[FMS-RUNTIME] broker = " + broker.kind());
    }

    @AfterAll
    static void stop() {
        broker.stop();
    }

    static String run() {
        return Long.toString(System.nanoTime(), 36);
    }

    static FmsRuntime.Config config(String clientId, Duration tick) {
        return new FmsRuntime.Config(broker.url(), clientId, MASTER, tick, 3);
    }

    static String idleState(String atNode) {
        return "{\"orderId\":\"\",\"lastNodeId\":\"" + atNode + "\",\"driving\":false,"
                + "\"batteryState\":{\"batteryCharge\":90},\"errors\":[],\"nodeStates\":[],\"edgeStates\":[],"
                + "\"actionStates\":[]}";
    }

    @Test
    void mqttPlanToOrderAndFmsTaskThroughTheRealAssembly() throws Exception {
        String run = run();
        long startedAfter = System.currentTimeMillis();
        FmsRuntime fms = new FmsRuntime(config("fms-rt-" + run, Duration.ofMillis(100)), Clock.systemUTC());
        PahoMessageBus peer = new PahoMessageBus(PahoMessageBus.Config.of(broker.url(), "peer-rt-" + run));
        try {
            List<String> orders = new CopyOnWriteArrayList<>();
            List<String> orderTopics = new CopyOnWriteArrayList<>();
            List<String> tasks = new CopyOnWriteArrayList<>();
            List<String> assignments = new CopyOnWriteArrayList<>();
            peer.subscribe("uagv/v2/ontrack/+/order", (t, p) -> {
                orderTopics.add(t);
                orders.add(p);
            });
            peer.subscribe(Topics.FMS_TASK, (t, p) -> tasks.add(p));
            peer.subscribe(Topics.FMS_ASSIGNMENT, (t, p) -> assignments.add(p));
            peer.connect();
            fms.start();

            // 계획(CARGO 1대) → PLANNED task 2건(BF→셀, 셀→검사)
            peer.publish(Topics.PLAN_RELEASED, "{\"msg_id\":\"" + UUID.randomUUID()
                    + "\",\"ts\":\"2026-11-16T10:00:00+09:00\",\"plan_id\":\"PLAN-RT\",\"version\":1,"
                    + "\"items\":[{\"seq\":1,\"spec\":\"CARGO\",\"qty\":1,\"planned_start\":null,\"priority\":0}]}");
            assertTrue(await(() -> tasks.size() >= 2, 5000), "계획이 fms/task 로 나온다");
            // 재시작해도 OnTrack 이 받도록 revision 은 시작 시각(밀리초)보다 크게 시작한다
            for (String t : tasks) {
                var m = java.util.regex.Pattern.compile("\"revision\":([0-9]+)").matcher(t);
                assertTrue(m.find(), t);
                assertTrue(Long.parseLong(m.group(1)) > startedAfter, "revision 이 시작 시각 기반이 아니다: " + t);
            }

            // 차체 AGV 4대가 대기 위치에서 쉬고 있다
            for (String agv : List.of("AGV-B01", "AGV-B02", "AGV-B03", "AGV-B04")) {
                peer.publish(Topics.agvState(agv), idleState("D_WB"));
            }
            assertTrue(await(() -> fms.handler().ignored() == 0 && fms.ticks() > 0, 3000));

            // 차 등록 + BF 도착 → 가장 가까운(동률이면 ID 순) AGV 에 order
            peer.publish(Topics.VEHICLE_EVENT, "{\"msg_id\":\"" + UUID.randomUUID()
                    + "\",\"ts\":\"2026-11-16T10:00:01+09:00\",\"event_type\":\"BODY_REGISTERED\","
                    + "\"body_no\":\"PV5-261116-0001\",\"spec\":\"CARGO\",\"plan_id\":\"PLAN-RT\",\"plan_seq\":1}");
            peer.publish(Topics.VEHICLE_EVENT, "{\"msg_id\":\"" + UUID.randomUUID()
                    + "\",\"ts\":\"2026-11-16T10:00:02+09:00\",\"event_type\":\"STEP\","
                    + "\"body_no\":\"PV5-261116-0001\",\"step_id\":\"BF\",\"phase\":\"ARRIVE\","
                    + "\"result\":null,\"ng_code\":null}");
            assertTrue(await(() -> !orders.isEmpty(), 5000), "order 가 AGV 토픽으로 나간다");
            assertEquals("uagv/v2/ontrack/AGV-B01/order", orderTopics.get(0));
            JsonNode order = JSON.readTree(orders.get(0));
            assertEquals("2.1.0", order.get("version").asString());
            assertEquals("D_WB", order.get("nodes").get(0).get("nodeId").asString());
            JsonNode lastNode = order.get("nodes").get(order.get("nodes").size() - 1);
            assertEquals("D_S2", lastNode.get("nodeId").asString(), "CARGO 의 기본 셀 S2 의 도킹 노드");

            // fms/task: 기준정보 스테이션 ID 와 eta_s (FmsMessages.from(clock, masterData) 적용)
            assertTrue(await(() -> tasks.stream().anyMatch(t -> t.contains("\"ASSIGNED\"")), 5000));
            JsonNode assigned = null;
            for (String t : tasks) {
                JsonNode n = JSON.readTree(t);
                if ("ASSIGNED".equals(n.get("status").asString())) {
                    assigned = n;
                }
            }
            assertEquals("ST-BF-OUT", assigned.get("from_station").asString());
            assertEquals("ST-S2-N", assigned.get("to_station").asString());
            assertEquals("AGV-B01", assigned.get("agv_id").asString());
            assertTrue(assigned.get("eta_s").asInt() > 0, "eta_s 는 기준정보 거리·속도로 계산된다");
            assertTrue(await(() -> !assignments.isEmpty(), 3000));

            assertEquals(0, fms.bus().handlerErrors());
            assertEquals(0, fms.bus().publishFailures());
            assertEquals(0, fms.handler().malformed());
            assertEquals(0, fms.tickFailures());
        } finally {
            peer.close();
            fms.stop();
        }
    }

    @Test
    void chassisWithRealMasterDataGoesFromBfStraightToInspection() throws Exception {
        String run = run();
        FmsRuntime fms = new FmsRuntime(config("fms-ch-" + run, Duration.ofMillis(100)), Clock.systemUTC());
        PahoMessageBus peer = new PahoMessageBus(PahoMessageBus.Config.of(broker.url(), "peer-ch-" + run)
                .withCleanSession(true));
        try {
            List<String> orders = new CopyOnWriteArrayList<>();
            List<String> tasks = new CopyOnWriteArrayList<>();
            peer.subscribe("uagv/v2/ontrack/+/order", (t, p) -> orders.add(p));
            peer.subscribe(Topics.FMS_TASK, (t, p) -> tasks.add(p));
            peer.connect();
            fms.start();

            peer.publish(Topics.agvState("AGV-B01"), idleState("D_WB"));
            // 설비 상태를 먼저 받아 두면(운영과 같은 상황) 예전에는 여기서 NullPointerException 이 났다
            peer.publish(Topics.equipStatus("S2-EQ1"), "{\"msg_id\":\"" + UUID.randomUUID()
                    + "\",\"ts\":\"2026-11-16T10:00:00+09:00\",\"equip_id\":\"S2-EQ1\",\"state\":\"RUN\","
                    + "\"current_body_no\":null,\"alarm_code\":null,\"source\":\"OPC_UA\"}");
            peer.publish(Topics.PLAN_RELEASED, "{\"msg_id\":\"" + UUID.randomUUID()
                    + "\",\"ts\":\"2026-11-16T10:00:00+09:00\",\"plan_id\":\"PLAN-CH\",\"version\":1,"
                    + "\"items\":[{\"seq\":1,\"spec\":\"CHASSIS\",\"qty\":1,\"planned_start\":null,\"priority\":0}]}");
            assertTrue(await(() -> tasks.size() >= 1, 5000));
            assertEquals(1, tasks.size(), "CHASSIS 는 task 1건(BF → Q1)");

            peer.publish(Topics.VEHICLE_EVENT, "{\"msg_id\":\"" + UUID.randomUUID()
                    + "\",\"ts\":\"2026-11-16T10:00:01+09:00\",\"event_type\":\"BODY_REGISTERED\","
                    + "\"body_no\":\"PV5-261116-9401\",\"spec\":\"CHASSIS\",\"plan_id\":\"PLAN-CH\",\"plan_seq\":1}");
            peer.publish(Topics.VEHICLE_EVENT, "{\"msg_id\":\"" + UUID.randomUUID()
                    + "\",\"ts\":\"2026-11-16T10:00:02+09:00\",\"event_type\":\"STEP\",\"body_no\":\"PV5-261116-9401\","
                    + "\"step_id\":\"BF\",\"phase\":\"ARRIVE\",\"result\":null,\"ng_code\":null}");
            assertTrue(await(() -> !orders.isEmpty(), 5000), "CHASSIS order 가 나간다");
            JsonNode order = JSON.readTree(orders.get(0));
            assertEquals("PLAN-CH-1-1-L1", order.get("orderId").asString());
            assertEquals("D_WB", order.get("nodes").get(0).get("nodeId").asString());
            JsonNode lastNode = order.get("nodes").get(order.get("nodes").size() - 1);
            assertEquals("D_Q1", lastNode.get("nodeId").asString(), "도착은 검사 라인 Q1 의 도킹 노드");
            assertTrue(await(() -> tasks.stream().anyMatch(t -> t.contains("\"ASSIGNED\"")), 5000));
            JsonNode assigned = JSON.readTree(tasks.get(tasks.size() - 1));
            assertEquals("ST-BF-OUT", assigned.get("from_station").asString());
            assertEquals("ST-Q1-IN", assigned.get("to_station").asString());
            assertEquals(0, fms.tickFailures());
            assertEquals(0, fms.bus().handlerErrors());
        } finally {
            peer.close();
            fms.stop();
        }
    }

    @Test
    void tickRunsPeriodicallyAndStopsOnStop() throws Exception {
        FmsRuntime fms = new FmsRuntime(config("fms-tick-" + run(), Duration.ofMillis(50)), Clock.systemUTC());
        fms.start();
        assertTrue(await(() -> fms.ticks() >= 5, 3000), "tick 이 주기적으로 돈다");
        assertTrue(fms.bus().isConnected());
        fms.stop();
        long after = fms.ticks();
        Thread.sleep(300);
        assertEquals(after, fms.ticks(), "stop 뒤에는 tick 이 더 돌지 않는다");
        assertFalse(fms.bus().isConnected(), "stop 이 브로커 연결을 닫는다");
        fms.stop(); // 두 번 불러도 안전
    }

    @Test
    void missingMasterDataStopsStartupBeforeAnyConnection() {
        FmsRuntime.Config c = new FmsRuntime.Config(broker.url(), "fms-bad-" + run(),
                Path.of("src", "test", "resources", "no-such-dir"), Duration.ofSeconds(1), 1);
        assertThrows(IllegalArgumentException.class, () -> new FmsRuntime(c, Clock.systemUTC()));
    }

    @Test
    void unreachableBrokerFailsStartAfterTheConfiguredAttempts() throws Exception {
        FmsRuntime.Config c = new FmsRuntime.Config("tcp://127.0.0.1:1", "fms-nob-" + run(), MASTER,
                Duration.ofSeconds(1), 2);
        FmsRuntime fms = new FmsRuntime(c, Clock.systemUTC());
        IllegalStateException e = assertThrows(IllegalStateException.class, fms::start);
        assertTrue(e.getMessage().contains("MQTT 연결 실패"), e.getMessage());
        assertEquals(0, fms.ticks(), "연결에 실패하면 tick 을 시작하지 않는다");
    }

    @Test
    void springApplicationStartsWiresAndClosesCleanly() {
        String run = run();
        ConfigurableApplicationContext ctx = SpringApplication.run(FmsApplication.class,
                "--fms.mqtt.url=" + broker.url(), "--fms.mqtt.client-id=fms-spring-" + run,
                "--fms.master-data-dir=" + MASTER, "--fms.tick-ms=50", "--spring.main.web-application-type=none");
        FmsRuntime fms = ctx.getBean(FmsRuntime.class);
        try {
            assertTrue(fms.bus().isConnected());
            assertTrue(await(() -> fms.ticks() >= 3, 3000));
            assertEquals(6, fms.masterData().agvs().size());
        } finally {
            ctx.close();
        }
        assertFalse(fms.bus().isConnected(), "컨텍스트 종료가 stop() 을 불러 연결을 닫는다");
    }
}
