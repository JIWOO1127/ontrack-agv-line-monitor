package com.sfaas3.team3.fms.mqtt;

import static org.junit.jupiter.api.Assertions.*;
import com.sfaas3.team3.fms.traffic.domain.ReservationTrafficManager;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

/** PR #112 리뷰(074cd4a 재검증)의 재현 시험: 점유 ON 에서 취소 뒤 이어 보내는 order 가 점유·취급 액션을 유지하는가. */
class ReviewTrafficResumeTest {
    @Test void cellRedirectMustNotBypassAnOccupiedFallbackDock() throws Exception {
        var f=new CellFaultReassignTest();f.setUp();
        var mapFixture=new TrafficHandlerTest();mapFixture.setUp();
        f.handler.setTraffic(new ReservationTrafficManager(mapFixture.mapOfWorld(),f.w.clock,Duration.ZERO,2));
        f.toDropoff();
        f.bus.publish(Topics.agvState("AGV-B03"),ReassignLostAgvTest.state("","N_S4",false,false,List.of(),""));
        f.equip("S1-EQ1","FAULT",null);
        f.cancelFinishes("J2",8,true);
        var orders=f.ordersTo(CellFaultReassignTest.AGV);
        assertTrue(orders.size()>=2,"redirect order must be evaluated");
        var resume=orders.get(orders.size()-1);
        var nodes=resume.path("nodes");
        assertFalse(nodes.get(nodes.size()-1).path("released").asBoolean(),
                "N_S4 is occupied by B03; resumed order must not release entry: "+resume);
    }

    // ---- 취소 뒤 이어 보낸 order 의 취급 액션·sequence offset (리뷰 2) ----
    private static CellFaultReassignTest withTraffic(int lookahead) throws Exception {
        var f = new CellFaultReassignTest();
        f.setUp();
        var mapFixture = new TrafficHandlerTest();
        mapFixture.setUp();
        f.handler.setTraffic(new ReservationTrafficManager(mapFixture.mapOfWorld(), f.w.clock, Duration.ZERO, lookahead));
        return f;
    }

    private static List<JsonNode> actionsOf(JsonNode order) {
        List<JsonNode> out = new ArrayList<>();
        order.path("nodes").forEach(n -> n.path("actions").forEach(out::add));
        return out;
    }

    @Test void loadedCellRedirectKeepsOnlyAFreshHardDropAndTheSequenceOffset() throws Exception {
        var f = withTraffic(Integer.MAX_VALUE);
        f.toDropoff();
        f.equip("S1-EQ1", "FAULT", null);
        f.cancelFinishes("J2", 8, true);
        var orders = f.ordersTo(CellFaultReassignTest.AGV);
        JsonNode resume = orders.get(orders.size() - 1);
        assertEquals(8, resume.path("nodes").get(0).path("sequenceId").asInt());
        var acts = actionsOf(resume);
        assertEquals(1, acts.size(), "싣고 있으니 하역만: " + resume);
        assertEquals("drop", acts.get(0).path("actionType").asString());
        assertEquals("HARD", acts.get(0).path("blockingType").asString());
        assertNotEquals(CellFaultReassignTest.TASK + "-drop", acts.get(0).path("actionId").asString(),
                "취소로 FAILED 가 된 옛 액션 id 와 겹치면 안 된다");
        JsonNode last = resume.path("nodes").get(resume.path("nodes").size() - 1);
        assertEquals(1, last.path("actions").size(), "하역은 마지막 노드에");
    }

    @Test void unloadedCellRedirectKeepsPickAndDropWithFreshIds() throws Exception {
        var f = withTraffic(Integer.MAX_VALUE);
        f.toPickup();
        f.equip("S1-EQ1", "FAULT", null);
        f.cancelFinishes("J1", 2, false);
        var orders = f.ordersTo(CellFaultReassignTest.AGV);
        JsonNode resume = orders.get(orders.size() - 1);
        var acts = actionsOf(resume);
        assertEquals(List.of("pick", "drop"), acts.stream().map(a -> a.path("actionType").asString()).toList(), resume.toString());
        var ids = acts.stream().map(a -> a.path("actionId").asString()).toList();
        assertFalse(ids.contains(CellFaultReassignTest.TASK + "-pick") || ids.contains(CellFaultReassignTest.TASK + "-drop"));
        JsonNode pickNode = null;
        for (JsonNode n : resume.path("nodes")) {
            if (n.path("actions").size() > 0 && "pick".equals(n.path("actions").get(0).path("actionType").asString())) {
                pickNode = n;
            }
        }
        assertNotNull(pickNode);
        assertEquals("N_BF", pickNode.path("nodeId").asString(), "싣는 곳은 출발지 노드");
    }

    @Test void resumeSuffixUpdateKeepsTheActualSequenceOffset() throws Exception {
        var f = withTraffic(1);
        f.toDropoff();
        f.equip("S1-EQ1", "FAULT", null);
        f.cancelFinishes("J2", 8, true);
        var orders = f.ordersTo(CellFaultReassignTest.AGV);
        JsonNode resume = orders.get(orders.size() - 1);
        assertFalse(resume.path("nodes").get(resume.path("nodes").size() - 1).path("released").asBoolean(),
                "lookahead 1: 끝까지 확정하지 않는다(horizon)");
        int before = orders.size();
        f.report(CellFaultReassignTest.st(CellFaultReassignTest.TASK, "J3", 10, true, true, List.of("N_S4"), ""));
        orders = f.ordersTo(CellFaultReassignTest.AGV);
        assertTrue(orders.size() > before, "도착 보고로 더 확정하는 갱신이 나가야 한다");
        JsonNode upd = orders.get(orders.size() - 1);
        assertEquals(10, upd.path("nodes").get(0).path("sequenceId").asInt(), "앵커 sequenceId 는 실제 offset 유지: " + upd);
        assertTrue(upd.path("orderUpdateId").asInt() > resume.path("orderUpdateId").asInt());
        assertEquals(1, actionsOf(upd).size(), "갱신에도 같은 하역 액션");
    }

    @Test void trafficOffResumeIsUnchanged() throws Exception {
        var f = new CellFaultReassignTest();
        f.setUp();
        f.toDropoff();
        f.equip("S1-EQ1", "FAULT", null);
        f.cancelFinishes("J2", 8, true);
        var orders = f.ordersTo(CellFaultReassignTest.AGV);
        JsonNode resume = orders.get(orders.size() - 1);
        assertTrue(actionsOf(resume).isEmpty());
        resume.path("nodes").forEach(n -> assertTrue(n.path("released").asBoolean()));
    }
}
