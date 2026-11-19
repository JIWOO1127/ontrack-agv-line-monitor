package com.sfaas3.team3.fms.mqtt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sfaas3.team3.fms.task.domain.TaskStatus;
import java.util.List;
import org.junit.jupiter.api.Test;

/** PR #107 리뷰 수정의 거절 경로: 지원 못 하는 재사용, 근거가 안 맞는 셀 고장 재경로, 취소 뒤 후보 제외. */
class ReviewFixesExtraTest {
    @Test void reusingAnAgvThatMovedOnToAnotherOrderIsRejectedBeforeAnyCancel() throws Exception {
        var f = new ManualReassignTest(); f.setUp(); f.setUpAssignedToOld();
        f.request("x1", ManualReassignTest.NEW);
        f.report(ManualReassignTest.OLD, CellFaultReassignTest.st(ManualReassignTest.TASK, "J1", 2, false, false,
                List.of(), ManualReassignTest.finished(f.cancelActionIdOf(ManualReassignTest.OLD))));
        f.report(ManualReassignTest.NEW, CellFaultReassignTest.st(ManualReassignTest.TASK, "P2", 0, true, false,
                List.of("J2", "N_BF", "N_S1"), ""));
        // OLD 가 다른 주문으로 넘어갔다
        f.report(ManualReassignTest.OLD, CellFaultReassignTest.st("OTHER", "J1", 0, false, false, List.of(), ""));
        f.request("x2", ManualReassignTest.OLD);
        f.assertRejected(0, "x2", "AGV_NOT_AVAILABLE");
        assertTrue(f.instantsTo(ManualReassignTest.NEW).isEmpty(), "기존 주문을 취소하기 전에 거절한다");
        assertEquals(ManualReassignTest.NEW, f.task().agvId());
    }

    @Test void notLoadedButTaskSaysDroppingOffIsBlockedAsCellFault() throws Exception {
        var f = new CellFaultReassignTest(); f.setUp(); f.toDropoff();
        f.equip("S1-EQ1", "FAULT", null);
        f.cancelFinishes("J2", 6, false); // 단계는 싣고 가는 중인데 loads 가 없다: 근거 불충분
        assertEquals(1, f.ordersTo(CellFaultReassignTest.AGV).size(), "새 order 를 내지 않는다");
        assertEquals(TaskStatus.BLOCKED, f.task().status());
        assertEquals("CELL_FAULT", f.task().blockCause());
    }

    @Test void targetExcludedAfterTheCancelIsRejectedWithoutAnOrder() throws Exception {
        var f = new ManualReassignTest(); f.setUp(); f.setUpAssignedToOld();
        f.request("x3", ManualReassignTest.NEW);
        f.w.dispatcher.excludeWhen(ManualReassignTest.NEW::equals); // 취소 확인을 기다리는 사이 충전 대상이 됐다
        f.cancelFinishes(false);
        f.assertRejected(0, "x3", "AGV_NOT_AVAILABLE");
        assertTrue(f.ordersTo(ManualReassignTest.NEW).isEmpty());
    }
}
