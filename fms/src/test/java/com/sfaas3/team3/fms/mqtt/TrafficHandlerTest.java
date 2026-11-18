package com.sfaas3.team3.fms.mqtt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sfaas3.team3.fms.TestWorld;
import com.sfaas3.team3.fms.task.domain.Task;
import com.sfaas3.team3.fms.task.domain.TaskStatus;
import com.sfaas3.team3.fms.traffic.domain.ReservationTrafficManager;
import com.sfaas3.team3.fms.traffic.domain.TrafficManager;
import com.sfaas3.team3.fms.traffic.domain.TrafficMap;
import com.sfaas3.team3.fms.traffic.domain.TrafficMap.LinkSpec;
import com.sfaas3.team3.fms.traffic.domain.TrafficMap.NodeSpec;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * T3-42 2-3: FmsMqttHandler 에 점유(TrafficManager)를 붙였을 때의 order 발행·갱신·대기 처리.
 * 점유를 안 켠 기본 동작(NONE)은 기존 시험이 그대로 지킨다. 여기서는 그것이 바뀌지 않았다는 것도 한 번 더 확인한다.
 */
class TrafficHandlerTest {
    static final JsonMapper JSON = JsonMapper.builder().build();
    static final String B01 = "AGV-B01";
    static final String BLOCKER = "AGV-P01"; // 부품 AGV: 차체 task 를 맡지 않으므로 "그냥 서 있는 AGV"로 쓴다
    static final String TASK = "PLAN-1-1-1-L1";
    static final String ORDER_FILTER = "uagv/v2/ontrack/+/order";

    TestWorld w;
    InMemoryMessageBus bus;
    FmsMqttHandler handler;

    @BeforeEach
    void setUp() {
        w = new TestWorld();
        bus = new InMemoryMessageBus();
        handler = new FmsMqttHandler(bus, w.board, w.fleet, w.dispatcher, VdaOrderBuilder.defaults(w.clock),
                new FmsMessages(w.clock), w.cells());
        handler.start();
    }

    // ---- 도우미 ----
    /** TestWorld 의 길 그래프를 그대로 TrafficMap 으로. P1·P2·P3 는 AGV 가 쉬는 곳(park). */
    TrafficMap mapOfWorld() {
        Set<String> parks = Set.of("P1", "P2", "P3");
        List<NodeSpec> nodes = new ArrayList<>();
        List<LinkSpec> links = new ArrayList<>();
        for (String n : w.md.graph().nodes()) {
            nodes.add(new NodeSpec(n, parks.contains(n) ? "park" : "aisle"));
            w.md.graph().edgesFrom(n).forEach(e -> links.add(new LinkSpec(e.from(), e.to(), e.network(), null, true)));
        }
        return TrafficMap.of(nodes, links, TrafficMap.DEFAULT_MULTI_OCCUPANCY_KINDS);
    }

    void trafficOn(int lookahead, Duration reportAfter) {
        handler.setTraffic(new ReservationTrafficManager(mapOfWorld(), w.clock, reportAfter, lookahead));
    }

    void report(String agv, String node, boolean driving, List<String> remaining) {
        bus.publish(Topics.agvState(agv), ReassignLostAgvTest.state(orderOf(agv), node, driving, false, remaining, ""));
    }

    String orderOf(String agv) {
        return B01.equals(agv) && w.board.task(TASK).isPresent() ? TASK : "";
    }

    void idle(String agv, String node) {
        bus.publish(Topics.agvState(agv), ReassignLostAgvTest.state("", node, false, false, List.of(), ""));
    }

    /** 차 한 대를 만들고 B01(P1)이 맡는 상태까지. */
    void assignToB01() {
        bus.publish(Topics.PLAN_RELEASED, FmsMqttHandlerTest.ONE_CAR_PLAN);
        idle(B01, "P1");
        idle("AGV-B02", "P2");
        handler.onBodyRegistered("PLAN-1", 1, "V1");
        handler.onStep("V1", "BF", "ARRIVE", null);
        assertEquals(B01, task().agvId());
    }

    Task task() {
        return w.board.task(TASK).orElseThrow();
    }

    List<JsonNode> orders(String agv) throws Exception {
        List<JsonNode> out = new ArrayList<>();
        for (String p : bus.publishedTo(ORDER_FILTER)) {
            JsonNode o = JSON.readTree(p);
            if (agv.equals(o.get("serialNumber").asString())) {
                out.add(o);
            }
        }
        return out;
    }

    JsonNode lastFmsTask() throws Exception {
        List<String> all = bus.publishedTo(Topics.FMS_TASK);
        return JSON.readTree(all.get(all.size() - 1));
    }

    // ---------------------------------------------------------------- 기본(점유 꺼짐)은 그대로

    @Test
    void withoutTrafficTheOrderIsTheSameAsBefore() throws Exception {
        assignToB01();
        List<JsonNode> o = orders(B01);
        assertEquals(1, o.size());
        for (JsonNode n : o.get(0).get("nodes")) {
            assertTrue(n.get("released").asBoolean());
            assertEquals(0, n.get("actions").size());
        }
        assertEquals(0, o.get(0).get("orderUpdateId").asInt());
        // 상태를 아무리 보내도 갱신 order 는 나가지 않는다
        report(B01, "J1", true, List.of("N_BF"));
        assertEquals(1, orders(B01).size());
    }

    // ---------------------------------------------------------------- 점유를 켜면 base/horizon + 액션

    @Test
    void firstOrderReleasesOnlyTheGrantedStepsAndCarriesHardActions() throws Exception {
        trafficOn(2, Duration.ofSeconds(3));
        assignToB01();
        JsonNode order = orders(B01).get(0);
        JsonNode nodes = order.get("nodes");
        // 경로: P1 → J1 → N_BF → J1 → J2 → (셀). 두 걸음 앞까지 = 노드 3개 확정
        assertEquals("P1", nodes.get(0).get("nodeId").asString());
        assertEquals("N_BF", nodes.get(2).get("nodeId").asString());
        for (int i = 0; i < nodes.size(); i++) {
            assertEquals(i < 3, nodes.get(i).get("released").asBoolean(), "노드 " + i);
        }
        JsonNode pick = nodes.get(2).get("actions").get(0);
        assertEquals("pick", pick.get("actionType").asString());
        assertEquals(TASK + "-pick", pick.get("actionId").asString());
        assertEquals("HARD", pick.get("blockingType").asString());
        JsonNode last = nodes.get(nodes.size() - 1);
        assertEquals("drop", last.get("actions").get(0).get("actionType").asString());
        assertFalse(last.get("released").asBoolean());
    }

    @Test
    void aStateReportExtendsTheOrderWithASuffixUpdateFromTheAnchor() throws Exception {
        trafficOn(2, Duration.ofSeconds(3));
        assignToB01();
        report(B01, "J1", true, List.of("N_BF", "J1", "J2"));
        List<JsonNode> o = orders(B01);
        assertEquals(2, o.size());
        JsonNode update = o.get(1);
        assertEquals(TASK, update.get("orderId").asString());
        assertTrue(update.get("orderUpdateId").asInt() > o.get(0).get("orderUpdateId").asInt());
        JsonNode nodes = update.get("nodes");
        assertEquals("N_BF", nodes.get(0).get("nodeId").asString(), "앵커 = 이전 마지막 확정 노드");
        assertEquals(4, nodes.get(0).get("sequenceId").asInt());
        assertTrue(nodes.get(0).get("released").asBoolean());
        assertEquals(TASK + "-pick", nodes.get(0).get("actions").get(0).get("actionId").asString(), "앵커의 액션은 그대로");
        assertTrue(nodes.get(1).get("released").asBoolean(), "J1(새로 확정)");
        assertFalse(nodes.get(2).get("released").asBoolean(), "그 뒤는 아직 horizon");

        // 같은 보고를 다시 받아도 갱신 order 는 늘지 않는다
        report(B01, "J1", true, List.of("N_BF", "J1", "J2"));
        assertEquals(2, orders(B01).size());
    }

    // ---------------------------------------------------------------- 막히면 BLOCKED, 풀리면 재개

    @Test
    void aWaitLongerThanTheThresholdBlocksTheTaskAndAFreedNodeResumesIt() throws Exception {
        trafficOn(2, Duration.ofSeconds(3));
        idle(BLOCKER, "J1"); // 쉬는 AGV 가 길목(J1)에 서 있다
        assignToB01();
        // 막혀서 J1 로는 못 나간다: 확정은 시작 노드 하나뿐
        long released = 0;
        for (JsonNode n : orders(B01).get(0).get("nodes")) {
            released += n.get("released").asBoolean() ? 1 : 0;
        }
        assertEquals(1, released);

        advance(2);
        assertEquals(TaskStatus.ASSIGNED, task().status(), "임계(3초) 전에는 알리지 않는다");
        advance(2);
        assertEquals(TaskStatus.BLOCKED, task().status());
        assertEquals(FmsMqttHandler.INTERSECTION_OCCUPIED, task().blockCause());
        assertEquals("BLOCKED", lastFmsTask().get("status").asString());
        assertEquals("INTERSECTION_OCCUPIED", lastFmsTask().get("block_cause").asString());

        // 길목이 비면 막힌 task 가 원래 단계로 돌아오고 이어서 확정된다
        idle(BLOCKER, "J2");
        assertEquals(TaskStatus.ASSIGNED, task().status());
        assertNull(task().blockCause());
        assertEquals(2, orders(B01).size(), "더 확정한 갱신 order");
    }

    void advance(int seconds) {
        for (int i = 0; i < seconds; i++) {
            w.clock.advance(Duration.ofSeconds(1));
            idle(B01, "P1");
            idle("AGV-B02", "P2");
            idle(BLOCKER, "J1");
            handler.tick();
        }
    }

    // ---------------------------------------------------------------- 훅: 완료·취소 때 놓기, 보낼 수 없을 때

    /** 호출을 기록하고 정해 둔 허가를 돌려주는 가짜. */
    static final class Recording implements TrafficManager {
        final List<String> calls = new ArrayList<>();
        int grantedCount = -1; // -1 이면 경로 전체

        @Override
        public Grant request(String agvId, String orderKey, List<String> path) {
            calls.add("request:" + agvId + ":" + orderKey);
            int n = grantedCount < 0 ? path.size() : grantedCount;
            return new Grant(agvId, orderKey, n, n == path.size());
        }

        @Override
        public List<Grant> onReport(String agvId, String lastNodeId) {
            calls.add("report:" + agvId + ":" + lastNodeId);
            return List.of();
        }

        @Override
        public List<Grant> release(String agvId) {
            calls.add("release:" + agvId);
            return List.of();
        }

        @Override
        public List<Grant> tick() {
            return List.of();
        }

        @Override
        public List<Waiting> waiting() {
            return List.of();
        }

        @Override
        public List<Waiting> reportableWaiting() {
            return List.of();
        }
    }

    @Test
    void everyStateReportIsPassedToTheTrafficManagerAndAFinishedTaskReleasesTheAgv() {
        Recording rec = new Recording();
        handler.setTraffic(rec);
        assignToB01();
        assertTrue(rec.calls.contains("request:" + B01 + ":" + TASK));
        assertTrue(rec.calls.contains("report:" + B01 + ":P1"), "쉬는 AGV 의 위치도 알린다(서 있는 AGV 도 길을 막는다)");
        w.board.fail(TASK, "test");
        handler.tick();
        assertTrue(rec.calls.contains("release:" + B01), rec.calls.toString());
    }

    @Test
    void aFinishedTaskIsReleasedOnlyOnce() {
        Recording rec = new Recording();
        handler.setTraffic(rec);
        assignToB01();
        int before = (int) rec.calls.stream().filter(c -> c.startsWith("release:")).count();
        w.board.fail(TASK, "test");
        handler.tick();
        handler.tick();
        long releases = rec.calls.stream().filter(c -> c.equals("release:" + B01)).count();
        assertEquals(before + 1, releases, "같은 task 에 대해 한 번만 놓는다");
    }

    @Test
    void whenNothingMayBeSentTheOrderIsHeldBackAndTheTaskIsBlocked() throws Exception {
        Recording rec = new Recording();
        rec.grantedCount = 0;
        handler.setTraffic(rec);
        assignToB01();
        assertEquals(0, orders(B01).size());
        assertEquals(TaskStatus.BLOCKED, task().status());
        assertEquals(FmsMqttHandler.ROUTE_BLOCKED, task().blockCause());
    }

    @Test
    void theWaitReasonsMapToTheProposedBlockCauses() {
        assertEquals("INTERSECTION_OCCUPIED", FmsMqttHandler.trafficCause(TrafficManager.WaitReason.ZONE_HELD));
        assertEquals("INTERSECTION_OCCUPIED", FmsMqttHandler.trafficCause(TrafficManager.WaitReason.NODE_HELD));
        assertEquals("EDGE_OCCUPIED", FmsMqttHandler.trafficCause(TrafficManager.WaitReason.CORRIDOR_OPPOSITE));
        assertEquals("ROUTE_BLOCKED", FmsMqttHandler.trafficCause(TrafficManager.WaitReason.UNKNOWN_ROUTE));
        assertEquals("ROUTE_BLOCKED", FmsMqttHandler.trafficCause(TrafficManager.WaitReason.POSITION_MISMATCH));
        assertEquals("DEADLOCK_SUSPECTED", FmsMqttHandler.trafficCause(TrafficManager.WaitReason.DEADLOCK_SUSPECTED));
    }
}
