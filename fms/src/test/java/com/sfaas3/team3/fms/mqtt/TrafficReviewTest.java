package com.sfaas3.team3.fms.mqtt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sfaas3.team3.fms.traffic.domain.ReservationTrafficManager;
import com.sfaas3.team3.fms.traffic.domain.TrafficMap;
import com.sfaas3.team3.fms.traffic.domain.TrafficMap.LinkSpec;
import com.sfaas3.team3.fms.traffic.domain.TrafficMap.NodeSpec;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** PR #112 리뷰(P1 3건)의 재현 시험: 같은 노드 재방문, 충전 order 의 점유 우회, 통신 끊긴 AGV 재배정 때 예약 해제. */
class TrafficReviewTest {

    private static String withSeq(String state, int seq) {
        return "{\"lastNodeSequenceId\":" + seq + "," + state.substring(1);
    }

    @Test
    void aRevisitedJunctionIsReadFromTheReportedSequenceNotFromTheNodeName() throws Exception {
        TrafficHandlerTest f = new TrafficHandlerTest();
        f.setUp();
        f.trafficOn(2, Duration.ofSeconds(3));
        f.assignToB01(); // P1 → J1(2) → N_BF(4) → J1(6)?? 아래 번호는 order 의 sequenceId(노드 i 는 2i)
        String first = withSeq(ReassignLostAgvTest.state(TrafficHandlerTest.TASK, "J1", true, false,
                List.of("N_BF", "J1", "J2", "N_S1"), ""), 2);
        f.bus.publish(Topics.agvState(TrafficHandlerTest.B01), first);
        // N_BF 보고를 놓쳤다: 두 번째 J1(sequenceId 6)이 왔다
        String second = withSeq(ReassignLostAgvTest.state(TrafficHandlerTest.TASK, "J1", false, true,
                List.of("J2", "N_S1"), ""), 6);
        f.bus.publish(Topics.agvState(TrafficHandlerTest.B01), second);
        List<JsonNode> orders = f.orders(TrafficHandlerTest.B01);
        JsonNode latest = orders.get(orders.size() - 1);
        JsonNode nodes = latest.get("nodes");
        assertTrue(nodes.get(nodes.size() - 1).get("released").asBoolean(),
                "sequenceId 6 의 J1 은 N_BF 를 지난 J1 이다: 목적지까지 확정해야 한다. 실제 order=" + latest);
    }

    @Test
    void aChargeOrderGoesThroughTheSameTrafficGrantAsATask() throws Exception {
        ChargeWiringTest c = new ChargeWiringTest();
        c.setUp();
        TrafficMap map = TrafficMap.of(
                List.of(new NodeSpec("P1", "park"), new NodeSpec("J1", "aisle"), new NodeSpec("D_CHB1", "dock"),
                        new NodeSpec("N_BF", "aisle"), new NodeSpec("J2", "aisle"), new NodeSpec("P2", "park"),
                        new NodeSpec("N_S1", "dock"), new NodeSpec("N_Q1", "dock"), new NodeSpec("D_CHB2", "dock")),
                List.of(new LinkSpec("P1", "J1", "BODY", null, true), new LinkSpec("J1", "D_CHB1", "BODY", null, true),
                        new LinkSpec("N_BF", "J1", "BODY", null, true), new LinkSpec("J1", "J2", "BODY", null, true),
                        new LinkSpec("P2", "J2", "BODY", null, true), new LinkSpec("J2", "N_S1", "BODY", null, true),
                        new LinkSpec("J2", "N_Q1", "BODY", null, true), new LinkSpec("J2", "D_CHB2", "BODY", null, true)),
                Set.of("park"));
        c.handler.setTraffic(new ReservationTrafficManager(map, c.clock, Duration.ZERO, 2));
        c.state("AGV-B03", "J1", 60, false); // 다른 AGV 가 길목 J1 에 서 있다
        c.state("AGV-B01", "P1", 15, false); // 배터리가 낮다 → 충전 order
        JsonNode order = c.ordersTo("AGV-B01").get(0);
        assertEquals("J1", order.get("nodes").get(1).get("nodeId").asString());
        assertFalse(order.get("nodes").get(1).get("released").asBoolean(),
                "J1 은 B03 이 서 있어 충전 order 도 들어가는 걸음을 확정하면 안 된다: " + order);
    }

    @Test
    void reassigningTheTaskOfALostAgvKeepsItsUnconfirmedPhysicalReservation() throws Exception {
        ReassignLostAgvTest f = new ReassignLostAgvTest();
        f.setUp();
        TrafficHandlerTest.Recording rec = new TrafficHandlerTest.Recording();
        f.handler.setTraffic(rec);
        f.setUpAssignedToLost();
        f.lastStateHeadingToPickup();
        f.advance(16, ReassignLostAgvTest.NEW);
        assertEquals(ReassignLostAgvTest.NEW, f.task().agvId(), "task 는 다른 AGV 로 넘어갔다");
        assertFalse(rec.calls.contains("release:" + ReassignLostAgvTest.LOST),
                "끊긴 AGV 는 간선 어디에 멈췄는지 모른다: 돌아오거나 취소가 확인될 때까지 예약을 유지한다. 호출=" + rec.calls);
    }

    // ---- 결합 시험(2026-11-19)에서 나온 것: 쉬는 AGV 가 남이 가야 할 막다른 곳에 서 있으면 기다리는 AGV 가 영영 못 간다 ----
    @Test
    void anIdleAgvBlockingAWaitingOneIsSentHomeSoTheWaiterCanGo() throws Exception {
        TrafficHandlerTest f = new TrafficHandlerTest();
        f.setUp();
        f.trafficOn(2, Duration.ofSeconds(3));
        f.handler.setParking((agv, from) -> java.util.Optional.of(List.of(from, "J2", "P3")));
        f.idle(TrafficHandlerTest.BLOCKER, "J1"); // 일 없는 AGV 가 길목에 서 있다
        f.assignToB01();
        f.advance(5);
        List<JsonNode> sent = f.orders(TrafficHandlerTest.BLOCKER);
        assertEquals(1, sent.size(), "길을 막는 쉬는 AGV 에게 대기 장소로 가는 order 를 한 번 보낸다");
        assertEquals("J1", sent.get(0).get("nodes").get(0).get("nodeId").asString());
        assertEquals("P3", sent.get(0).get("nodes").get(2).get("nodeId").asString());
        f.advance(5);
        assertEquals(1, f.orders(TrafficHandlerTest.BLOCKER).size(), "같은 AGV 에게 계속 보내지 않는다");
    }

    @Test
    void withoutAParkingPlanAnIdleBlockerIsLeftAlone() throws Exception {
        TrafficHandlerTest f = new TrafficHandlerTest();
        f.setUp();
        f.trafficOn(2, Duration.ofSeconds(3));
        f.idle(TrafficHandlerTest.BLOCKER, "J1");
        f.assignToB01();
        f.advance(5);
        assertEquals(0, f.orders(TrafficHandlerTest.BLOCKER).size());
    }

    // ---- #107 병합 뒤: 취소 뒤 이어 보내는 order(셀 고장 재경로)는 점유 켠 경우에도 옛 경로 갱신·예약을 남기지 않는다 ----
    @Test
    void aCellFaultResumeOrderDropsTheOldReservationAndNeverGetsAnOldPathUpdate() throws Exception {
        CellFaultReassignTest f = new CellFaultReassignTest();
        f.setUp();
        TrafficHandlerTest.Recording rec = new TrafficHandlerTest.Recording();
        f.handler.setTraffic(rec);
        f.toDropoff();
        f.equip("S1-EQ1", "FAULT", null);
        f.cancelFinishes("J2", 6, true);
        assertEquals(2, f.ordersTo(CellFaultReassignTest.AGV).size(), "취소 뒤 이어 보내는 order 하나");
        assertTrue(rec.calls.contains("release:" + CellFaultReassignTest.AGV),
                "취소가 확인됐으니 옛 앞길 예약을 놓는다: " + rec.calls);
        f.report(CellFaultReassignTest.st(CellFaultReassignTest.TASK, "J2", 6, true, true, List.of("N_S4"), ""));
        assertEquals(2, f.ordersTo(CellFaultReassignTest.AGV).size(), "옛 경로의 갱신 order 는 더 나가지 않는다");
    }
}
