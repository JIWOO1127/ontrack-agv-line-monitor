package com.sfaas3.team3.fms.dispatch.domain;

import static com.sfaas3.team3.fms.TestWorld.item;
import static com.sfaas3.team3.fms.TestWorld.plan;
import static org.junit.jupiter.api.Assertions.*;

import com.sfaas3.team3.fms.TestWorld;
import com.sfaas3.team3.fms.cell.domain.CellSelector.CellStatus;
import com.sfaas3.team3.fms.dispatch.domain.Dispatcher.Assignment;
import com.sfaas3.team3.fms.dispatch.domain.Dispatcher.AssignmentReason;
import com.sfaas3.team3.fms.dispatch.domain.Dispatcher.Round;
import com.sfaas3.team3.fms.fleet.domain.FleetRegistry.AgvReport;
import com.sfaas3.team3.fms.task.domain.TaskStatus;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

/** S04: 준비된 task → 쉬는 같은 종류 AGV 중 가장 가까운 것. 쉬는 AGV 없음/끊긴 경로/없는 노드 → 대기. */
class DispatcherTest {
    final TestWorld w = new TestWorld();

    /** 차 n 대가 BF 에 도착해 leg 1 이 준비된 상태. */
    void readyCars(String spec, int n) {
        w.board.applyPlan(plan("P", 1, item(1, spec, n, 0)));
        for (int i = 1; i <= n; i++) {
            w.board.registerBody("P", 1, "V" + i);
            w.board.onStep("V" + i, "BF", "ARRIVE", null);
        }
    }

    Round run() {
        return w.dispatcher.dispatch(w.board, w.fleet, w.cells());
    }

    // ---- 정상
    @Test
    void assignsTheNearestIdleAgv() {
        readyCars("CARGO", 1);
        w.idleAt("AGV-B01", "P1"); // BF 까지 3+4 = 7
        w.idleAt("AGV-B02", "P2"); // 2+10+4 = 16
        w.idleAt("AGV-B03", "P3"); // 1+5+10+4 = 20
        Round r = run();
        assertEquals(1, r.assignments().size());
        Assignment a = r.assignments().get(0);
        assertEquals("AGV-B01", a.agvId());
        assertEquals(AssignmentReason.NEAREST, a.reason());
        assertEquals(7.0, a.pickupDistanceM(), 1e-9);
        assertEquals("S1", a.cellId());
        assertEquals(TaskStatus.ASSIGNED, a.task().status());
        assertEquals("AGV-B01", a.task().agvId());
        assertTrue(r.waiting().isEmpty());
    }

    @Test
    void orderPathRunsFromTheAgvThroughTheBufferToTheCellWithoutRepeatingTheJunction() {
        readyCars("CARGO", 1);
        w.idleAt("AGV-B01", "P1");
        Assignment a = run().assignments().get(0);
        assertEquals(List.of("P1", "J1", "N_BF", "J1", "J2", "N_S1"), a.nodePath(),
                "AGV→BF(P1,J1,N_BF) 다음 BF→S1(J1,J2,N_S1), BF 노드는 한 번만");
    }

    @Test
    void nearestIsDecidedByRouteDistanceNotById() {
        readyCars("CARGO", 1);
        w.idleAt("AGV-B01", "P3"); // 20
        w.idleAt("AGV-B03", "P1"); // 7
        assertEquals("AGV-B03", run().assignments().get(0).agvId());
    }

    @Test
    void equalDistancesPickTheSmallerAgvId() {
        readyCars("CARGO", 1);
        w.idleAt("AGV-B02", "P1");
        w.idleAt("AGV-B01", "P1");
        assertEquals("AGV-B01", run().assignments().get(0).agvId());
    }

    @Test
    void eachAgvTakesOneTaskPerRoundAndTheRestWait() {
        // 셀은 겹치지 않게(CARGO→S1,S4 / PASSENGER→S2) 사양을 섞어 AGV 부족만 남긴다
        w.board.applyPlan(plan("P", 1, item(1, "CARGO", 2, 0), item(2, "PASSENGER", 1, 0)));
        w.board.registerBody("P", 1, "V1");
        w.board.registerBody("P", 1, "V2");
        w.board.registerBody("P", 2, "V3");
        for (String v : List.of("V1", "V2", "V3")) {
            w.board.onStep(v, "BF", "ARRIVE", null);
        }
        w.idleAt("AGV-B01", "P1");
        w.idleAt("AGV-B02", "P2");
        Round r = run();
        assertEquals(2, r.assignments().size());
        assertEquals(List.of("AGV-B01", "AGV-B02"), r.assignments().stream().map(Assignment::agvId).toList());
        assertEquals(1, r.waiting().size());
        assertEquals(Dispatcher.NO_IDLE_AGV, r.waiting().get(0).reason());
        assertEquals(TaskStatus.PLANNED, w.board.task("P-2-1-L1").orElseThrow().status(), "대기 task 는 그대로 PLANNED");
        assertTrue(w.board.task("P-2-1-L1").orElseThrow().ready());
    }

    @Test
    void agvsAlreadyHoldingATaskAreNotCandidates() {
        readyCars("CARGO", 2);
        w.idleAt("AGV-B01", "P1");
        run();
        // B01 이 task 를 가진 채로 다시 "쉬는 것처럼" 보고해도 배정하지 않는다
        w.idleAt("AGV-B01", "P1");
        Round r = run();
        assertTrue(r.assignments().isEmpty());
        assertEquals(Dispatcher.NO_IDLE_AGV, r.waiting().get(0).reason());
    }

    @Test
    void waitingTaskIsAssignedOnALaterRoundWhenAnAgvBecomesIdle() {
        readyCars("CARGO", 1);
        assertEquals(Dispatcher.NO_IDLE_AGV, run().waiting().get(0).reason());
        w.idleAt("AGV-B02", "P2");
        assertEquals("AGV-B02", run().assignments().get(0).agvId());
    }

    // ---- 비었거나 범위 밖
    @Test
    void noIdleAgvMeansWaitingNotFailing() {
        readyCars("CARGO", 1);
        Round r = run();
        assertTrue(r.assignments().isEmpty());
        assertEquals(Dispatcher.NO_IDLE_AGV, r.waiting().get(0).reason());
        assertEquals(TaskStatus.PLANNED, w.board.task("P-1-1-L1").orElseThrow().status());
    }

    @Test
    void drivingErroredOrLostAgvsAreNotIdle() {
        readyCars("CARGO", 1);
        w.fleet.onReport(new AgvReport("AGV-B01", null, "P1", true, 80.0, 0, false));   // 주행 중
        w.fleet.onReport(new AgvReport("AGV-B02", null, "P2", false, 80.0, 1, false));  // 오류
        w.idleAt("AGV-B03", "P3");
        w.clock.advance(Duration.ofSeconds(6));                                           // 전부 끊김
        assertEquals(Dispatcher.NO_IDLE_AGV, run().waiting().get(0).reason());
        w.idleAt("AGV-B03", "P3");                                                        // B03 만 복구
        assertEquals("AGV-B03", run().assignments().get(0).agvId());
    }

    @Test
    void partsAgvsNeverTakeBodyTasks() {
        readyCars("CARGO", 1);
        w.idleAt("AGV-P01", "PX");
        assertEquals(Dispatcher.NO_IDLE_AGV, run().waiting().get(0).reason());
    }

    @Test
    void disconnectedRouteMeansWaitingWithNoRoute() {
        readyCars("CARGO", 1);
        w.idleAt("AGV-B01", "ISLAND");
        Round r = run();
        assertTrue(r.assignments().isEmpty());
        assertEquals(Dispatcher.NO_ROUTE, r.waiting().get(0).reason());
        assertEquals(TaskStatus.PLANNED, w.board.task("P-1-1-L1").orElseThrow().status());
    }

    @Test
    void anAgvThatCannotReachIsSkippedInFavourOfOneThatCan() {
        readyCars("CARGO", 1);
        w.idleAt("AGV-B01", "ISLAND");
        w.idleAt("AGV-B03", "P3");
        assertEquals("AGV-B03", run().assignments().get(0).agvId());
    }

    @Test
    void unknownNodeMeansWaitingWithUnknownNode() {
        readyCars("CARGO", 1);
        w.idleAt("AGV-B01", "GHOST_NODE");
        Round r = run();
        assertEquals(Dispatcher.UNKNOWN_NODE, r.waiting().get(0).reason());
        assertTrue(r.assignments().isEmpty());
    }

    @Test
    void unknownSpecWaits() {
        readyCars("MYSTERY", 1);
        w.idleAt("AGV-B01", "P1");
        assertEquals(Dispatcher.UNKNOWN_SPEC, run().waiting().get(0).reason());
    }

    // ---- 셀 선택(S13)
    @Test
    void goesToTheDefaultCellUnlessItIsOccupied() {
        readyCars("CARGO", 1);
        w.idleAt("AGV-B01", "P1");
        w.cellStatus.put("S1", new CellStatus("S1", false, true));
        Assignment a = run().assignments().get(0);
        assertEquals("S4", a.cellId(), "차 있으면 overflow_cell");
        assertEquals(AssignmentReason.NEAREST, a.reason(), "점유로 넘긴 것은 셀 고장 재배정이 아니다");
    }

    @Test
    void faultedDefaultCellReassignsWithTheFaultReason() {
        readyCars("CARGO", 1);
        w.idleAt("AGV-B01", "P1");
        w.cellStatus.put("S1", new CellStatus("S1", true, false));
        Assignment a = run().assignments().get(0);
        assertEquals("S4", a.cellId());
        assertEquals(AssignmentReason.REASSIGN_CELL_FAULT, a.reason());
    }

    @Test
    void waitsWhenNoCellIsUsable() {
        readyCars("CARGO", 1);
        w.idleAt("AGV-B01", "P1");
        w.cellStatus.put("S1", new CellStatus("S1", true, false));
        w.cellStatus.put("S4", new CellStatus("S4", false, true));
        Round r = run();
        assertEquals(Dispatcher.NO_CELL, r.waiting().get(0).reason());
        assertEquals(TaskStatus.PLANNED, w.board.task("P-1-1-L1").orElseThrow().status());
        assertNull(w.board.task("P-1-1-L1").orElseThrow().destination(), "대기 중인 task 는 셀을 잡지 않는다");
    }

    @Test
    void twoCarsOfTheSameSpecDoNotShareACell() {
        readyCars("CARGO", 2);
        w.idleAt("AGV-B01", "P1");
        w.idleAt("AGV-B02", "P2");
        Round r = run();
        assertEquals(List.of("S1", "S4"), r.assignments().stream().map(Assignment::cellId).toList(),
                "첫 차가 S1 을 잡으면 둘째 차는 overflow S4");
    }

    @Test
    void aCellStaysReservedAcrossRounds() {
        readyCars("CARGO", 2);
        w.idleAt("AGV-B01", "P1");
        assertEquals("S1", run().assignments().get(0).cellId());
        w.idleAt("AGV-B02", "P2");
        assertEquals("S4", run().assignments().get(0).cellId());
    }

    // ---- leg 2
    @Test
    void leg2GoesFromTheCellToInspection() {
        readyCars("CARGO", 1);
        w.idleAt("AGV-B01", "P1");
        run();
        w.board.onStep("V1", "S1", "END", "OK");
        w.idleAt("AGV-B02", "P2");
        Round r = run();
        assertEquals(1, r.assignments().size());
        Assignment a = r.assignments().get(0);
        assertEquals("P-1-1-L2", a.task().taskId());
        assertEquals("AGV-B02", a.agvId());
        assertNull(a.cellId());
        assertEquals(List.of("P2", "J2", "N_S1", "J2", "J3", "N_Q1"), a.nodePath());
    }

    @Test
    void readyQueueOrderDecidesWhoGetsTheOnlyAgv() {
        w.board.applyPlan(plan("P", 1, item(1, "CARGO", 1, 0), item(2, "PASSENGER", 1, 9)));
        for (int seq = 1; seq <= 2; seq++) {
            w.board.registerBody("P", seq, "V" + seq);
            w.board.onStep("V" + seq, "BF", "ARRIVE", null);
        }
        w.idleAt("AGV-B01", "P1");
        Round r = run();
        assertEquals("P-2-1-L1", r.assignments().get(0).task().taskId(), "우선순위 9 가 먼저");
        assertEquals("P-1-1-L1", r.waiting().get(0).taskId());
    }
}
