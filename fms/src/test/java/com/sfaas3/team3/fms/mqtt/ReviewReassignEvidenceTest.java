package com.sfaas3.team3.fms.mqtt;

import static org.junit.jupiter.api.Assertions.*;
import java.util.List;
import org.junit.jupiter.api.Test;

/** PR #107 리뷰(승재 님)의 경계 시험 3개. 시뮬레이터로 확인한 결함의 회귀 시험이다. */
class ReviewReassignEvidenceTest {
    @Test void loadedCancelMustNotRouteBackThroughPickupWhenTaskStatusLagged() throws Exception {
        var f=new CellFaultReassignTest();f.setUp();f.toPickup();
        f.equip("S1-EQ1","FAULT",null);
        f.cancelFinishes("J2",8,true);
        var order=f.ordersTo(CellFaultReassignTest.AGV).get(1);
        assertFalse(order.path("nodes").toString().contains("N_BF"),"Cancel State says loaded after BF but new route returns to BF: "+order);
    }
    @Test void returningToPreviousOwnerMustKeepItsLastNodeSequence() throws Exception {
        var f=new ManualReassignTest();f.setUp();f.setUpAssignedToOld();
        f.request("review-r1",ManualReassignTest.NEW);
        f.report(ManualReassignTest.OLD,CellFaultReassignTest.st(ManualReassignTest.TASK,"J1",2,false,false,List.of(),ManualReassignTest.finished(f.cancelActionIdOf(ManualReassignTest.OLD))));
        f.report(ManualReassignTest.NEW,CellFaultReassignTest.st(ManualReassignTest.TASK,"P2",0,true,false,List.of("J2","N_BF","N_S1"),""));
        f.request("review-r2",ManualReassignTest.OLD);
        f.report(ManualReassignTest.NEW,CellFaultReassignTest.st(ManualReassignTest.TASK,"P2",0,false,false,List.of(),ManualReassignTest.finished(f.cancelActionIdOf(ManualReassignTest.NEW))));
        assertEquals(ManualReassignTest.OLD,f.task().agvId());
        var orders=f.ordersTo(ManualReassignTest.OLD);
        var order=orders.get(orders.size()-1);
        assertEquals(2,order.path("nodes").get(0).path("sequenceId").asInt(),"Returning owner remembers lastNodeSequenceId=2; simulator rejects zero");
    }
    @Test void manualTargetMustRespectChargingExclusion() throws Exception {
        var f=new ManualReassignTest();f.setUp();f.setUpAssignedToOld();
        f.w.dispatcher.excludeWhen(ManualReassignTest.NEW::equals);
        f.request("review-r3",ManualReassignTest.NEW);
        assertTrue(f.instantsTo(ManualReassignTest.OLD).isEmpty(),"Do not cancel an ongoing job for an excluded target AGV");
    }
}
