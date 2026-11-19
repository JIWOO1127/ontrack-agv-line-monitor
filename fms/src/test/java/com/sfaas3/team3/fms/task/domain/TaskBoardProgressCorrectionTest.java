package com.sfaas3.team3.fms.task.domain;

import static com.sfaas3.team3.fms.TestWorld.item;
import static com.sfaas3.team3.fms.TestWorld.plan;
import static org.junit.jupiter.api.Assertions.*;

import com.sfaas3.team3.fms.TestWorld;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 중간 보고가 빠져도 정확한 orderId·적재물·픽업 통과를 근거로 단계를 건너 보정한다. 되돌아가지 않는다. */
class TaskBoardProgressCorrectionTest {
    static final String ID = "P-1-1-L1";
    final TestWorld w = new TestWorld();
    final TaskBoard board = w.board;
    String body;

    @BeforeEach
    void setUp() {
        board.applyPlan(plan("P", 1, item(1, "CARGO", 2, 0)));
        board.registerBody("P", 1, "V1");
        board.registerBody("P", 1, "V2");
        board.onStep("V1", "BF", "ARRIVE", null);
        board.onStep("V2", "BF", "ARRIVE", null);
        board.assign(ID, "AGV-B01", "S1");
        body = board.task(ID).orElseThrow().vehicleNo();
    }

    AgvProgress rep(String order, String node, boolean driving, boolean finished, List<String> loads, List<String> pending) {
        return new AgvProgress("AGV-B01", order, node, driving, finished, loads, pending);
    }

    TaskStatus status() {
        return board.task(ID).orElseThrow().status();
    }

    @Test
    void lostMiddleReportsStillReachDropoffWhenTheRightLoadIsAboardAndPickupNodeIsPassed() {
        board.onAgvProgress(rep(ID, "P1", true, false, List.of(), List.of("N_BF")));
        assertEquals(TaskStatus.TO_PICKUP, status());
        // LOADING 보고가 통째로 빠짐: 정지 상태 보고 없이 적재물이 있고 픽업 노드는 지났다
        board.onAgvProgress(rep(ID, "J2", false, false, List.of(body), List.of("N_S1")));
        assertEquals(TaskStatus.TO_DROPOFF, status());
    }

    @Test
    void stoppedAtDropoffWithEmptyLoadAndFinishedOrderCompletesInOneReport() {
        board.onAgvProgress(rep(ID, "J2", false, false, List.of(body), List.of("N_S1"))); // ASSIGNED → ... 일부만
        board.onAgvProgress(rep(ID, "J2", false, false, List.of(body), List.of("N_S1")));
        assertEquals(TaskStatus.TO_DROPOFF, status());
        board.onAgvProgress(rep(ID, "N_S1", false, true, List.of(), List.of()));
        assertEquals(TaskStatus.COMPLETED, status());
        assertTrue(board.busyAgvs().isEmpty());
    }

    @Test
    void wrongLoadIsNotCorrectedAndBlocksTheTask() {
        board.onAgvProgress(rep(ID, "P1", true, false, List.of(), List.of("N_BF")));
        board.onAgvProgress(rep(ID, "J2", false, false, List.of("OTHER-BODY"), List.of("N_S1")));
        assertEquals(TaskStatus.BLOCKED, status());
        assertEquals("LOAD_MISMATCH", board.task(ID).orElseThrow().blockCause());
        assertEquals(TaskStatus.TO_PICKUP, board.task(ID).orElseThrow().suspendedStatus());
    }

    @Test
    void rightLoadButPickupNodeStillAheadIsNotCorrected() {
        board.onAgvProgress(rep(ID, "P1", true, false, List.of(), List.of("N_BF")));
        board.onAgvProgress(rep(ID, "J1", false, false, List.of(body), List.of("N_BF", "N_S1")));
        assertEquals(TaskStatus.TO_PICKUP, status());
    }

    @Test
    void anotherOrderIdIsIgnored() {
        board.onAgvProgress(rep("OLD", "J2", false, false, List.of(body), List.of("N_S1")));
        assertEquals(TaskStatus.ASSIGNED, status());
    }

    @Test
    void sameReportTwiceGivesTheSameResultAndNeverGoesBack() {
        board.onAgvProgress(rep(ID, "P1", true, false, List.of(), List.of("N_BF")));
        AgvProgress r = rep(ID, "J2", false, false, List.of(body), List.of("N_S1"));
        board.onAgvProgress(r);
        long rev = board.task(ID).orElseThrow().revision();
        assertTrue(board.onAgvProgress(r).isEmpty());
        assertEquals(rev, board.task(ID).orElseThrow().revision());
        board.onAgvProgress(rep(ID, "P1", true, false, List.of(), List.of("N_BF"))); // 늦게 온 옛 보고
        assertEquals(TaskStatus.TO_DROPOFF, status());
    }

    @Test
    void unknownOrEmptyLoadsDoNotSkipStages() {
        board.onAgvProgress(rep(ID, "P1", true, false, null, null));
        board.onAgvProgress(rep(ID, "J2", false, false, null, List.of("N_S1")));
        assertEquals(TaskStatus.TO_PICKUP, status(), "적재물을 모르면 건너뛰지 않는다");
        board.onAgvProgress(rep(ID, "J2", false, false, List.of(), List.of("N_S1")));
        assertEquals(TaskStatus.TO_PICKUP, status(), "비어 있으면 픽업했다는 근거가 아니다");
    }
}
