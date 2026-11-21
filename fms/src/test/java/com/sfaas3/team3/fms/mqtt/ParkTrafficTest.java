package com.sfaas3.team3.fms.mqtt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sfaas3.team3.fms.masterdata.domain.MasterData.AgvType;
import com.sfaas3.team3.fms.park.domain.ParkPolicy;
import com.sfaas3.team3.fms.traffic.domain.ReservationTrafficManager;
import com.sfaas3.team3.fms.traffic.domain.TrafficMap;
import com.sfaas3.team3.fms.traffic.domain.TrafficMap.LinkSpec;
import com.sfaas3.team3.fms.traffic.domain.TrafficMap.NodeSpec;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * T3-92 + #139(교차로 점유) 합친 뒤: 점유가 켜져 있으면 PARK order(대기 시간 복귀·길 막는 AGV 치우기)도 점유의 허가를 거치고,
 * 한 AGV 에 PARK order 가 둘 나가지 않으며, 끝나거나 취소되면 예약을 놓는다.
 */
class ParkTrafficTest {

    /** ParkReturnTest 의 길 그래프를 그대로 점유 배치로. 대기 자리(home)는 여러 대가 설 수 있는 park. */
    static TrafficMap mapOf(ParkReturnTest p) {
        Set<String> parks = new HashSet<>(ParkReturnTest.HOMES.values());
        List<NodeSpec> nodes = new ArrayList<>();
        List<LinkSpec> links = new ArrayList<>();
        for (String n : p.md.graph().nodes()) {
            nodes.add(new NodeSpec(n, parks.contains(n) ? "park" : "aisle"));
            p.md.graph().edgesFrom(n).forEach(e -> links.add(new LinkSpec(e.from(), e.to(), e.network(), null, true)));
        }
        return TrafficMap.of(nodes, links, TrafficMap.DEFAULT_MULTI_OCCUPANCY_KINDS);
    }

    static boolean released(JsonNode order, int i) {
        return order.get("nodes").get(i).get("released").asBoolean();
    }

    @Test
    void 점유_켬_대기_시간_복귀_order도_점유_허가를_거쳐_남이_선_노드는_확정하지_않는다() throws Exception {
        ParkReturnTest p = new ParkReturnTest();
        p.setUp();
        p.handler.setTraffic(new ReservationTrafficManager(mapOf(p), p.clock, Duration.ZERO, 2));
        p.idle("AGV-B01", "N_S1");
        p.idle("AGV-B02", "J1"); // B01 의 집 가는 길목(J1)에 다른 AGV 가 서 있다
        p.waitSeconds(10, () -> { p.idle("AGV-B01", "N_S1"); p.idle("AGV-B02", "J1"); });

        List<JsonNode> park = p.parkOrdersTo("AGV-B01");
        assertEquals(1, park.size(), "대기 시간 뒤 복귀 order 하나");
        assertEquals(List.of("N_S1", "J2", "J1", "P1"), ParkReturnTest.nodesOf(park.get(0)));
        assertTrue(released(park.get(0), 0));
        assertFalse(released(park.get(0), 2), "B02 가 서 있는 J1 은 확정하지 않는다(점유 예약을 거쳤다): " + park.get(0));
    }

    @Test
    void 점유_켬_길을_막아_치워진_AGV에는_대기_시간이_지나도_PARK_order가_한_번뿐이다() throws Exception {
        TrafficHandlerTest f = new TrafficHandlerTest();
        f.setUp();
        f.trafficOn(2, Duration.ofSeconds(3));
        java.util.function.BiFunction<String, String, Optional<List<String>>> home =
                (agv, from) -> Optional.of(List.of(from, "J2", "P3"));
        f.handler.setParking(home);
        f.handler.enablePark(new ParkPolicy(Duration.ofSeconds(10), Map.of(TrafficHandlerTest.BLOCKER, "P3"),
                Map.of(TrafficHandlerTest.BLOCKER, AgvType.PARTS)), home); // 대기 시간 복귀도 켬
        f.idle(TrafficHandlerTest.BLOCKER, "J1"); // 일 없는 AGV 가 길목에 서 있다
        f.assignToB01();
        f.advance(5);
        assertEquals(1, f.orders(TrafficHandlerTest.BLOCKER).size(), "길을 막아 바로 치운다(#139)");

        f.advance(25); // 대기 시간(10초)이 지나도
        List<JsonNode> sent = f.orders(TrafficHandlerTest.BLOCKER);
        assertEquals(1, sent.size(), "같은 AGV 에 PARK order 가 둘 나가지 않는다: " + sent);
        assertTrue(sent.get(0).get("orderId").asString().startsWith("PARK-" + TrafficHandlerTest.BLOCKER + "-"));
    }

    @Test
    void 점유_켬_복귀_order는_예약을_거치고_집에_닿으면_예약을_놓는다() throws Exception {
        ParkReturnTest p = new ParkReturnTest();
        p.setUp();
        TrafficHandlerTest.Recording rec = new TrafficHandlerTest.Recording();
        p.handler.setTraffic(rec);
        p.idle("AGV-B01", "N_S1");
        p.waitSeconds(10, () -> p.idle("AGV-B01", "N_S1"));
        String park = p.parkOrdersTo("AGV-B01").get(0).get("orderId").asString();
        assertTrue(rec.calls.contains("request:AGV-B01:" + park), "복귀 order 도 점유 허가를 받는다: " + rec.calls);
        assertFalse(rec.calls.contains("release:AGV-B01"));

        p.state("AGV-B01", park, "P1", 80.0, false, true, ""); // 집 도착
        assertTrue(rec.calls.contains("release:AGV-B01"), "도착하면 앞길 예약을 놓는다: " + rec.calls);
    }

    @Test
    void 점유_켬_복귀_중_새_작업이면_취소가_끝난_뒤_예약을_놓고_task_허가를_받는다() throws Exception {
        ParkReturnTest p = new ParkReturnTest();
        p.setUp();
        TrafficHandlerTest.Recording rec = new TrafficHandlerTest.Recording();
        p.handler.setTraffic(rec);
        p.idle("AGV-B01", "N_S1");
        p.waitSeconds(10, () -> p.idle("AGV-B01", "N_S1"));
        String park = p.parkOrdersTo("AGV-B01").get(0).get("orderId").asString();
        p.state("AGV-B01", park, "J2", 80.0, true, false, ""); // 집으로 가는 중
        p.oneCarArrivesAtBf();
        JsonNode cancel = p.instantActionsTo("AGV-B01").get(0).get("actions").get(0);
        assertFalse(rec.calls.contains("release:AGV-B01"), "취소가 확인되기 전에는 예약을 유지한다: " + rec.calls);

        String done = "{\"actionId\":\"" + cancel.get("actionId").asString()
                + "\",\"actionType\":\"cancelOrder\",\"actionStatus\":\"FINISHED\"}";
        p.state("AGV-B01", park, "J1", 80.0, false, true, done);
        int release = rec.calls.indexOf("release:AGV-B01");
        int task = rec.calls.indexOf("request:AGV-B01:PLAN-1-1-1-L1");
        assertTrue(release >= 0 && task > release, "예약을 놓은 뒤 task 허가를 받는다: " + rec.calls);
        assertEquals("AGV-B01", p.board.task("PLAN-1-1-1-L1").orElseThrow().agvId());
    }
}
