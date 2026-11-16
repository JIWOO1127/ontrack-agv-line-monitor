package com.sfaas3.team3.fms.e2e;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sfaas3.team3.fms.mqtt.Topics;
import com.sfaas3.team3.fms.mqtt.adapter.PahoMessageBus;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * <b>이미 떠 있는 FMS(예: docker compose 의 fms-1)를 블랙박스로</b> 시험한다. 이 테스트는 FMS 를 띄우지 않는다.
 * 설비 DAS·OnTrack·AGV 시뮬레이터 역할을 모두 <b>가짜(테스트 메시지)</b>로 대신하고, FMS 가 내보내는
 * order·fms/task·fms/assignment 만 관찰한다.
 *
 * <p>실행: {@code FMS_E2E_MQTT_URL=tcp://localhost:1883 ./gradlew cleanTest test --tests "*MosquittoE2ETest"}.
 * 환경변수가 없으면 건너뛴다(`FMS_MQTT_URL` 을 쓰지 않는 이유: 그 변수는 다른 테스트가 자기 FMS 를 같은 브로커에
 * 붙이는 데 쓰므로, 컨테이너 FMS 와 둘이 되어 서로의 메시지에 반응한다).
 *
 * <p>테스트 메시지 표시: plan_id `TEST-E2E-…`, body_no `PV5-261116-9…`. 운영 메시지와 섞이지 않는다.
 * 송수신 전체는 build/e2e-transcript.txt 에 남긴다. 메시지 형식은 interface.md 와 팀 fixture 를 따른다.
 */
@EnabledIfEnvironmentVariable(named = "FMS_E2E_MQTT_URL", matches = ".+")
class MosquittoE2ETest {
    static final JsonMapper JSON = JsonMapper.builder().build();
    static final Path FIXTURES = Path.of("..", "docs", "design", "fixtures");
    static final Path TRANSCRIPT = Path.of("build", "e2e-transcript.txt");
    static final List<String> LOG = new CopyOnWriteArrayList<>();
    static final List<String> AGVS = List.of("AGV-B01", "AGV-B02", "AGV-B03", "AGV-B04");

    static PahoMessageBus peer;
    static final List<Seen> seen = new CopyOnWriteArrayList<>();
    static int headerId = 1000;

    record Seen(String topic, JsonNode json) {}

    @BeforeAll
    static void connect() throws Exception {
        String env = System.getenv("FMS_E2E_MQTT_URL");
        String url = (env != null && !env.isBlank() ? env : System.getProperty("fms.e2e.mqtt.url")).trim();
        // 1회용 시험 클라이언트: cleanSession=true 로 연결해, 끝난 뒤 브로커에 오프라인 세션·구독이 남지 않게 한다.
        peer = new PahoMessageBus(PahoMessageBus.Config
                .of(url, "e2e-peer-" + Long.toString(System.nanoTime(), 36)).withCleanSession(true));
        for (String f : List.of(Topics.FMS_TASK, Topics.FMS_ASSIGNMENT, "uagv/v2/ontrack/+/order")) {
            peer.subscribe(f, (t, p) -> {
                LOG.add(stamp() + " FMS→  " + t + "  " + p);
                seen.add(new Seen(t, JSON.readTree(p)));
            });
        }
        peer.connect();
        LOG.add(stamp() + " (peer connected to " + url + ")");
    }

    @AfterAll
    static void close() throws Exception {
        peer.close();
        Files.createDirectories(TRANSCRIPT.getParent());
        Files.write(TRANSCRIPT, LOG, StandardCharsets.UTF_8);
        System.out.println("[E2E] transcript: " + TRANSCRIPT.toAbsolutePath());
    }

    // ------------------------------------------------------------------ 도우미
    static String stamp() {
        return Instant.now().toString();
    }

    static void send(String topic, String payload) {
        LOG.add(stamp() + " TEST→ " + topic + "  " + payload);
        peer.publish(topic, payload);
    }

    static String now() {
        return OffsetDateTime.now(ZoneOffset.ofHours(9)).toString();
    }

    static String fixture(String name) throws IOException {
        return Files.readString(FIXTURES.resolve(name), StandardCharsets.UTF_8);
    }

    /** 팀 fixture(agv-state.json)를 바탕으로 한 가짜 AGV state. */
    static String agvState(String agv, String orderId, String node, boolean driving, boolean remaining)
            throws IOException {
        ObjectNode n = (ObjectNode) JSON.readTree(fixture("agv-state.json"));
        n.put("headerId", ++headerId);
        n.put("timestamp", Instant.now().toString());
        n.put("serialNumber", agv);
        n.put("orderId", orderId == null ? "" : orderId);
        n.put("lastNodeId", node);
        n.put("driving", driving);
        n.set("loads", JSON.createArrayNode());
        ArrayNode ns = JSON.createArrayNode();
        if (remaining) {
            ns.addObject().put("nodeId", "remaining");
        }
        n.set("nodeStates", ns);
        n.set("edgeStates", JSON.createArrayNode());
        n.set("actionStates", JSON.createArrayNode());
        return n.toString();
    }

    static String idle(String agv, String node) throws IOException {
        return agvState(agv, null, node, false, false);
    }

    static String vehicleEvent(String type, String body, String planId, int seq, String step, String phase,
            String result, String msgId) {
        if (type.equals("BODY_REGISTERED")) {
            return "{\"msg_id\":\"" + msgId + "\",\"ts\":\"" + now() + "\",\"event_type\":\"BODY_REGISTERED\","
                    + "\"body_no\":\"" + body + "\",\"spec\":\"CARGO\",\"plan_id\":\"" + planId + "\",\"plan_seq\":"
                    + seq + "}";
        }
        return "{\"msg_id\":\"" + msgId + "\",\"ts\":\"" + now() + "\",\"event_type\":\"STEP\",\"body_no\":\""
                + body + "\",\"step_id\":\"" + step + "\",\"phase\":\"" + phase + "\",\"result\":"
                + (result == null ? "null" : "\"" + result + "\"") + ",\"ng_code\":null}";
    }

    static boolean await(BooleanSupplier c, long ms) throws InterruptedException {
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end) {
            if (c.getAsBoolean()) {
                return true;
            }
            Thread.sleep(25);
        }
        return c.getAsBoolean();
    }

    static List<JsonNode> where(String topicMatch, Predicate<JsonNode> p) {
        List<JsonNode> out = new ArrayList<>();
        for (Seen s : seen) {
            if (s.topic().matches(topicMatch) && p.test(s.json())) {
                out.add(s.json());
            }
        }
        return out;
    }

    static List<String> statuses(String taskId) {
        return where("ontrack/v1/fms/task", j -> taskId.equals(j.get("task_id").asString())).stream()
                .map(j -> j.get("status").asString()).toList();
    }

    static String lastStatus(String taskId) {
        List<String> s = statuses(taskId);
        return s.isEmpty() ? null : s.get(s.size() - 1);
    }

    static List<String> nodeIds(JsonNode order) {
        List<String> ids = new ArrayList<>();
        order.get("nodes").forEach(n -> ids.add(n.get("nodeId").asString()));
        return ids;
    }

    /** 가짜 AGV 가 order 를 수행한다고 보고하는 state 5개(진행 규칙은 FMS 의 A-PRG). */
    static void fakeAgvRuns(String agv, String taskId, String atStart, String pickup, String drop) throws Exception {
        send(Topics.agvState(agv), agvState(agv, taskId, atStart, true, true));
        assertTrue(await(() -> "TO_PICKUP".equals(lastStatus(taskId)), 4000), taskId + " " + statuses(taskId));
        send(Topics.agvState(agv), agvState(agv, taskId, pickup, false, true));
        assertTrue(await(() -> "LOADING".equals(lastStatus(taskId)), 4000), taskId + " " + statuses(taskId));
        send(Topics.agvState(agv), agvState(agv, taskId, pickup, true, true));
        assertTrue(await(() -> "TO_DROPOFF".equals(lastStatus(taskId)), 4000), taskId + " " + statuses(taskId));
        send(Topics.agvState(agv), agvState(agv, taskId, drop, false, true));
        assertTrue(await(() -> "UNLOADING".equals(lastStatus(taskId)), 4000), taskId + " " + statuses(taskId));
        send(Topics.agvState(agv), agvState(agv, taskId, drop, false, false));
        assertTrue(await(() -> "COMPLETED".equals(lastStatus(taskId)), 4000), taskId + " " + statuses(taskId));
    }

    // ------------------------------------------------------------------ 시나리오
    @Test
    void planToDispatchToCompletionOverRealMosquitto() throws Exception {
        String run = Long.toString(System.nanoTime() % 100000, 36).toUpperCase();
        String planId = "TEST-E2E-" + run;
        String body = "PV5-261116-9" + String.format("%03d", Math.abs(run.hashCode()) % 1000);
        String t1 = planId + "-1-1-L1";
        String t2 = planId + "-1-1-L2";

        // 1) AGV 상태 수신: 차체 AGV 4대가 대기 위치(ST-WAIT-B → D_WB)에서 쉰다
        for (String agv : AGVS) {
            send(Topics.agvState(agv), idle(agv, "D_WB"));
        }
        Thread.sleep(500);

        // 2) 계획 수신 → PLANNED task 2건
        send(Topics.PLAN_RELEASED, "{\"msg_id\":\"" + UUID.randomUUID() + "\",\"ts\":\"" + now()
                + "\",\"plan_id\":\"" + planId + "\",\"version\":1,\"items\":[{\"seq\":1,\"spec\":\"CARGO\","
                + "\"qty\":1,\"planned_start\":null,\"priority\":0}]}");
        assertTrue(await(() -> statuses(t1).contains("PLANNED") && statuses(t2).contains("PLANNED"), 5000),
                "계획이 fms/task PLANNED 로 나온다: " + statuses(t1) + statuses(t2));
        JsonNode planned2 = where("ontrack/v1/fms/task", j -> t2.equals(j.get("task_id").asString())).get(0);
        assertEquals("BODY_TRANSFER", planned2.get("type").asString());
        assertEquals("ST-Q1-IN", planned2.get("to_station").asString(), "leg 2 의 도착은 검사 스테이션 ID");
        assertTrue(planned2.get("eta_s").isNull(), "PLANNED 는 eta 없음");
        assertTrue(planned2.has("msg_id"));

        // 3) BODY_REGISTERED: 차체 번호가 task 에 붙지만 아직 출발하지 않는다
        send(Topics.VEHICLE_EVENT, vehicleEvent("BODY_REGISTERED", body, planId, 1, null, null, null,
                UUID.randomUUID().toString()));
        Thread.sleep(800);
        assertTrue(where("uagv/v2/ontrack/.+/order", j -> t1.equals(j.get("orderId").asString())).isEmpty(),
                "BF 도착 전에는 order 가 없다");

        // 4) STEP BF ARRIVE → 5) 자동 배차 → 6) order 발행
        String arriveMsg = UUID.randomUUID().toString();
        String arrive = vehicleEvent("STEP", body, planId, 1, "BF", "ARRIVE", null, arriveMsg);
        send(Topics.VEHICLE_EVENT, arrive);
        assertTrue(await(() -> !where("uagv/v2/ontrack/.+/order", j -> t1.equals(j.get("orderId").asString()))
                .isEmpty(), 5000), "order 가 AGV 토픽으로 나간다");
        Seen orderSeen = seen.stream().filter(s -> s.topic().endsWith("/order")
                && t1.equals(s.json().get("orderId").asString())).findFirst().orElseThrow();
        String agv = orderSeen.json().get("serialNumber").asString();
        assertTrue(AGVS.contains(agv), agv);
        assertEquals("uagv/v2/ontrack/" + agv + "/order", orderSeen.topic());
        assertEquals("2.1.0", orderSeen.json().get("version").asString());
        assertEquals("ontrack", orderSeen.json().get("manufacturer").asString());
        List<String> path = nodeIds(orderSeen.json());
        assertEquals("D_WB", path.get(0));
        assertTrue(path.contains("D_BF"), "출발지 BF 를 지난다: " + path);
        assertEquals("D_S2", path.get(path.size() - 1), "CARGO 의 기본 셀 S2: " + path);

        // 7) fms/task ASSIGNED: 스테이션 ID, ETA, AGV
        assertTrue(await(() -> statuses(t1).contains("ASSIGNED"), 5000), statuses(t1).toString());
        JsonNode assigned = where("ontrack/v1/fms/task",
                j -> t1.equals(j.get("task_id").asString()) && "ASSIGNED".equals(j.get("status").asString())).get(0);
        assertEquals("ST-BF-OUT", assigned.get("from_station").asString());
        assertEquals("ST-S2-N", assigned.get("to_station").asString());
        assertEquals(agv, assigned.get("agv_id").asString());
        assertEquals(body, assigned.get("body_no").asString());
        assertTrue(assigned.get("eta_s").asInt() > 0, "eta_s=" + assigned.get("eta_s"));
        JsonNode assignment = where("ontrack/v1/fms/assignment", j -> t1.equals(j.get("task_id").asString())).get(0);
        assertEquals("NEAREST", assignment.get("reason").asString());
        assertEquals(agv, assignment.get("agv_id").asString());

        // 추가: 같은 msg_id 를 다시 보내도 order·task 가 늘지 않는다(중복 제거)
        int ordersBefore = where("uagv/v2/ontrack/.+/order", j -> t1.equals(j.get("orderId").asString())).size();
        int tasksBefore = statuses(t1).size();
        send(Topics.VEHICLE_EVENT, arrive);
        Thread.sleep(2000);
        assertEquals(ordersBefore, where("uagv/v2/ontrack/.+/order", j -> t1.equals(j.get("orderId").asString())).size(),
                "같은 msg_id 는 한 번만 처리");
        assertEquals(tasksBefore, statuses(t1).size());
        // 추가: 형식이 틀린 메시지는 FMS 를 죽이지 않는다
        send(Topics.VEHICLE_EVENT, "not json");
        send(Topics.VEHICLE_EVENT, "{\"msg_id\":\"" + UUID.randomUUID() + "\",\"event_type\":\"STEP\"}");

        // 추가: AGV 작업 상태 전이(leg 1) — 가짜 AGV
        fakeAgvRuns(agv, t1, "D_WB", "D_BF", "D_S2");
        List<String> s1 = statuses(t1);
        assertEquals(List.of("PLANNED", "ASSIGNED", "TO_PICKUP", "LOADING", "TO_DROPOFF", "UNLOADING", "COMPLETED"),
                s1.stream().distinct().toList(), "leg 1 전이 순서: " + s1);
        assertEquals(0, where("ontrack/v1/fms/task", j -> t1.equals(j.get("task_id").asString())
                && "COMPLETED".equals(j.get("status").asString())).get(0).get("eta_s").asInt());

        // leg 2: 셀 S2 의 END OK → 검사 라인(Q1)으로
        send(Topics.VEHICLE_EVENT, vehicleEvent("STEP", body, planId, 1, "S2", "END", "OK",
                UUID.randomUUID().toString()));
        assertTrue(await(() -> !where("uagv/v2/ontrack/.+/order", j -> t2.equals(j.get("orderId").asString()))
                .isEmpty(), 5000), "leg 2 order");
        JsonNode order2 = where("uagv/v2/ontrack/.+/order", j -> t2.equals(j.get("orderId").asString())).get(0);
        String agv2 = order2.get("serialNumber").asString();
        List<String> path2 = nodeIds(order2);
        assertEquals("D_Q1", path2.get(path2.size() - 1), path2.toString());
        fakeAgvRuns(agv2, t2, "D_S2", "D_S2", "D_Q1");
        assertEquals("COMPLETED", lastStatus(t2));

        // 정리: 가짜 AGV 를 대기 위치로 되돌려 다음 실행에 영향을 남기지 않는다
        for (String a : AGVS) {
            send(Topics.agvState(a), idle(a, "D_WB"));
        }
        Thread.sleep(500);
        assertFalse(LOG.isEmpty());
        assertNotNull(agv2);
    }

    /**
     * CHASSIS(BF→Q1 한 구간)와 CARGO(BF→셀→Q1 두 구간)를 같이 투입한다. 설비 상태(`equip/status`)를 먼저 받아 둔다:
     * 수정 전에는 이 상태에서 CHASSIS 가 배차 전체를 멈췄다(order 0건).
     */
    @Test
    void chassisAndCargoMixedOverRealMosquitto() throws Exception {
        String run = Long.toString(System.nanoTime() % 100000, 36).toUpperCase();
        String planId = "TEST-E2E-MIX-" + run;
        String cargoBody = "PV5-261116-9" + String.format("%03d", Math.abs((run + "c").hashCode()) % 1000);
        String chassisBody = "PV5-261116-9" + String.format("%03d", Math.abs((run + "s").hashCode()) % 1000);
        String cargo1 = planId + "-1-1-L1";
        String cargo2 = planId + "-1-1-L2";
        String chassis1 = planId + "-2-1-L1";
        String chassis2 = planId + "-2-1-L2";

        for (String agv : AGVS) {
            send(Topics.agvState(agv), idle(agv, "D_WB"));
        }
        send(Topics.equipStatus("S2-EQ1"), "{\"msg_id\":\"" + UUID.randomUUID() + "\",\"ts\":\"" + now()
                + "\",\"equip_id\":\"S2-EQ1\",\"state\":\"RUN\",\"current_body_no\":null,\"alarm_code\":null,"
                + "\"source\":\"OPC_UA\"}");
        Thread.sleep(500);

        // 계획: seq 1 = CARGO, seq 2 = CHASSIS
        send(Topics.PLAN_RELEASED, "{\"msg_id\":\"" + UUID.randomUUID() + "\",\"ts\":\"" + now()
                + "\",\"plan_id\":\"" + planId + "\",\"version\":1,\"items\":["
                + "{\"seq\":1,\"spec\":\"CARGO\",\"qty\":1,\"planned_start\":null,\"priority\":0},"
                + "{\"seq\":2,\"spec\":\"CHASSIS\",\"qty\":1,\"planned_start\":null,\"priority\":0}]}");
        assertTrue(await(() -> statuses(cargo1).contains("PLANNED") && statuses(cargo2).contains("PLANNED")
                && statuses(chassis1).contains("PLANNED"), 5000),
                "계획이 task 로 나온다: " + statuses(cargo1) + statuses(cargo2) + statuses(chassis1));
        JsonNode chassisPlanned = where("ontrack/v1/fms/task", j -> chassis1.equals(j.get("task_id").asString())).get(0);
        assertEquals("ST-BF-OUT", chassisPlanned.get("from_station").asString());
        assertEquals("ST-Q1-IN", chassisPlanned.get("to_station").asString(), "CHASSIS 는 처음부터 검사 라인이 도착");
        Thread.sleep(500);
        assertTrue(statuses(chassis2).isEmpty(), "CHASSIS 는 두 번째 구간 task 가 없다: " + statuses(chassis2));

        // 두 차량 등록, CHASSIS 가 BF 에 먼저 도착한다
        send(Topics.VEHICLE_EVENT, vehicleEvent("BODY_REGISTERED", cargoBody, planId, 1, null, null, null,
                UUID.randomUUID().toString()));
        send(Topics.VEHICLE_EVENT, vehicleEvent("BODY_REGISTERED", chassisBody, planId, 2, null, null, null,
                UUID.randomUUID().toString()));
        Thread.sleep(500);
        send(Topics.VEHICLE_EVENT, vehicleEvent("STEP", chassisBody, planId, 2, "BF", "ARRIVE", null,
                UUID.randomUUID().toString()));
        send(Topics.VEHICLE_EVENT, vehicleEvent("STEP", cargoBody, planId, 1, "BF", "ARRIVE", null,
                UUID.randomUUID().toString()));

        assertTrue(await(() -> !where("uagv/v2/ontrack/.+/order", j -> chassis1.equals(j.get("orderId").asString()))
                .isEmpty() && !where("uagv/v2/ontrack/.+/order", j -> cargo1.equals(j.get("orderId").asString()))
                .isEmpty(), 6000), "CHASSIS 와 CARGO 모두 order 가 나간다(둘 중 하나가 다른 쪽을 막지 않는다)");
        JsonNode chassisOrder = where("uagv/v2/ontrack/.+/order", j -> chassis1.equals(j.get("orderId").asString())).get(0);
        JsonNode cargoOrder = where("uagv/v2/ontrack/.+/order", j -> cargo1.equals(j.get("orderId").asString())).get(0);
        List<String> chassisPath = nodeIds(chassisOrder);
        List<String> cargoPath = nodeIds(cargoOrder);
        assertEquals("D_Q1", chassisPath.get(chassisPath.size() - 1), "CHASSIS 의 도착은 Q1: " + chassisPath);
        assertTrue(chassisPath.contains("D_BF"), "출발지 BF 를 지난다: " + chassisPath);
        assertEquals("D_S2", cargoPath.get(cargoPath.size() - 1), "CARGO 의 도착은 기본 셀 S2: " + cargoPath);
        String agvChassis = chassisOrder.get("serialNumber").asString();
        String agvCargo = cargoOrder.get("serialNumber").asString();
        assertTrue(!agvChassis.equals(agvCargo), "서로 다른 AGV 에 배정: " + agvChassis + " / " + agvCargo);

        assertTrue(await(() -> statuses(chassis1).contains("ASSIGNED") && statuses(cargo1).contains("ASSIGNED"), 5000));
        JsonNode chassisAssigned = where("ontrack/v1/fms/task",
                j -> chassis1.equals(j.get("task_id").asString()) && "ASSIGNED".equals(j.get("status").asString())).get(0);
        assertEquals("ST-BF-OUT", chassisAssigned.get("from_station").asString());
        assertEquals("ST-Q1-IN", chassisAssigned.get("to_station").asString());
        assertEquals(agvChassis, chassisAssigned.get("agv_id").asString());
        assertTrue(chassisAssigned.get("eta_s").asInt() > 0);

        // CHASSIS: 한 구간으로 완료(가짜 AGV)
        fakeAgvRuns(agvChassis, chassis1, "D_WB", "D_BF", "D_Q1");
        assertEquals(List.of("PLANNED", "ASSIGNED", "TO_PICKUP", "LOADING", "TO_DROPOFF", "UNLOADING", "COMPLETED"),
                statuses(chassis1).stream().distinct().toList(), "CHASSIS 전이 순서: " + statuses(chassis1));

        // CARGO: BF→셀(leg 1) 완료 → 셀 END OK → 셀→Q1(leg 2) 완료
        fakeAgvRuns(agvCargo, cargo1, "D_WB", "D_BF", "D_S2");
        send(Topics.VEHICLE_EVENT, vehicleEvent("STEP", cargoBody, planId, 1, "S2", "END", "OK",
                UUID.randomUUID().toString()));
        assertTrue(await(() -> !where("uagv/v2/ontrack/.+/order", j -> cargo2.equals(j.get("orderId").asString()))
                .isEmpty(), 5000), "CARGO 의 두 번째 구간 order");
        JsonNode cargoOrder2 = where("uagv/v2/ontrack/.+/order", j -> cargo2.equals(j.get("orderId").asString())).get(0);
        String agvCargo2 = cargoOrder2.get("serialNumber").asString();
        List<String> cargoPath2 = nodeIds(cargoOrder2);
        assertEquals("D_Q1", cargoPath2.get(cargoPath2.size() - 1), cargoPath2.toString());
        fakeAgvRuns(agvCargo2, cargo2, "D_S2", "D_S2", "D_Q1");
        assertEquals("COMPLETED", lastStatus(cargo2));
        assertTrue(statuses(chassis2).isEmpty(), "CHASSIS 의 두 번째 구간 task 는 끝까지 없다");

        // 정리: 가짜 AGV 를 대기 위치로 되돌린다
        for (String a : AGVS) {
            send(Topics.agvState(a), idle(a, "D_WB"));
        }
        Thread.sleep(500);
    }
}
