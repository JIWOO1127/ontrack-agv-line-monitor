package com.sfaas3.team3.fms.mqtt;

import static com.sfaas3.team3.fms.mqtt.BrokerSupport.await;
import static org.junit.jupiter.api.Assertions.*;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import com.sfaas3.team3.fms.TestWorld;
import com.sfaas3.team3.fms.mqtt.adapter.PahoMessageBus;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * 계획 단계 4: "브로커에 계획을 넣으면 order, fms/task 가 mosquitto_sub 에 보인다" 를 실제 MQTT 브로커로 확인한다.
 * 브로커: 기본 임베디드 Moquette(<b>Mosquitto 아님</b>), 환경변수 FMS_MQTT_URL 이 있으면 그 브로커.
 * AGV 시뮬레이터·OnTrack 은 가짜(테스트가 대신 발행/구독)이고, vehicle/event 는 스키마 대기라 핸들러 진입점을 직접 호출한다.
 */
class FmsMqttIntegrationTest {
    static final JsonMapper JSON = JsonMapper.builder().build();
    static BrokerSupport broker;

    @BeforeAll
    static void start() throws Exception {
        broker = BrokerSupport.start();
        System.out.println("[FMS-IT] broker = " + broker.kind());
    }

    @AfterAll
    static void stop() {
        broker.stop();
    }

    @Test
    void planOverARealBrokerProducesTasksAndAnOrder() throws Exception {
        String run = Long.toString(System.nanoTime(), 36);
        PahoMessageBus fmsBus = new PahoMessageBus(PahoMessageBus.Config.of(broker.url(), "fms-it-" + run));
        PahoMessageBus peer = new PahoMessageBus(PahoMessageBus.Config.of(broker.url(), "peer-it-" + run));
        try {
            TestWorld w = new TestWorld();
            FmsMqttHandler handler = new FmsMqttHandler(fmsBus, w.board, w.fleet, w.dispatcher,
                    VdaOrderBuilder.defaults(w.clock), new FmsMessages(w.clock), w.cells());
            handler.start();

            List<String> orderTopics = new CopyOnWriteArrayList<>();
            List<String> orderBodies = new CopyOnWriteArrayList<>();
            List<String> tasks = new CopyOnWriteArrayList<>();
            peer.subscribe("uagv/v2/ontrack/+/order", (t, p) -> {
                orderTopics.add(t);
                orderBodies.add(p);
            });
            peer.subscribe(Topics.FMS_TASK, (t, p) -> tasks.add(p));
            peer.subscribe(Topics.FMS_ASSIGNMENT, (t, p) -> { });
            fmsBus.connect();
            peer.connect();

            // 1) 계획 → PLANNED task 가 화면 토픽으로 나온다
            peer.publish(Topics.PLAN_RELEASED, "{\"msg_id\":\"it\",\"ts\":\"2026-11-16T10:00:00+09:00\",\"plan_id\":\"PLAN-IT\","
                    + "\"version\":1,\"items\":[{\"seq\":1,\"spec\":\"CARGO\",\"qty\":1,\"planned_start\":null,\"priority\":0}]}");
            assertTrue(await(() -> tasks.size() >= 2, 5000), "fms/task 가 보인다");
            assertTrue(orderBodies.isEmpty(), "출발 조건 전에는 order 가 없다");

            // 2) 쉬는 AGV 의 VDA state → 위치를 안다
            peer.publish(Topics.agvState("AGV-B01"), "{\"orderId\":\"\",\"lastNodeId\":\"P1\",\"driving\":false,"
                    + "\"batteryState\":{\"batteryCharge\":90},\"errors\":[],\"nodeStates\":[],\"edgeStates\":[],\"actionStates\":[]}");
            assertTrue(await(() -> w.fleet.snapshot("AGV-B01").orElseThrow().idle(), 5000));

            // 3) 차 도착 → order 가 AGV 토픽으로 나간다
            handler.onBodyRegistered("PLAN-IT", 1, "PV5-IT-0001");
            handler.onStep("PV5-IT-0001", "BF", "ARRIVE", null);
            assertTrue(await(() -> !orderBodies.isEmpty(), 5000), "order 가 브로커로 나가 구독자에게 보인다");
            assertEquals("uagv/v2/ontrack/AGV-B01/order", orderTopics.get(0));
            JsonNode order = JSON.readTree(orderBodies.get(0));
            assertEquals("PLAN-IT-1-1-L1", order.get("orderId").asString());
            assertEquals("AGV-B01", order.get("serialNumber").asString());
            assertEquals(6, order.get("nodes").size());
            assertTrue(await(() -> tasks.stream().anyMatch(t -> t.contains("\"ASSIGNED\"")), 5000));
            assertEquals(0, fmsBus.handlerErrors());
            assertEquals(0, fmsBus.publishFailures());
        } finally {
            peer.close();
            fmsBus.close();
        }
    }
}
