package com.sfaas3.team3.fms.task.domain;

import static com.sfaas3.team3.fms.TestWorld.item;
import static com.sfaas3.team3.fms.TestWorld.plan;
import static org.junit.jupiter.api.Assertions.*;

import com.sfaas3.team3.fms.TestWorld;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 배정·진행·막힘·취소·AGV 점유. */
class TaskBoardFlowTest {
    final TestWorld w = new TestWorld();
    final TaskBoard board = w.board;

    @BeforeEach
    void setUp() {
        board.applyPlan(plan("P", 1, item(1, "CARGO", 2, 0)));
        board.registerBody("P", 1, "V1");
        board.registerBody("P", 1, "V2");
        board.onStep("V1", "BF", "ARRIVE", null);
        board.onStep("V2", "BF", "ARRIVE", null);
    }

    static AgvProgress at(String agv, String order, String node, boolean driving, boolean finished) {
        return new AgvProgress(agv, order, node, driving, finished);
    }

    // ---- 배정
    @Test
    void assigningLeg1FixesTheCellAndFillsLeg2Source() {
        Task t = board.assign("P-1-1-L1", "AGV-B01", "S1");
        assertEquals(TaskStatus.ASSIGNED, t.status());
        assertEquals("AGV-B01", t.agvId());
        assertEquals("S1", t.destination());
        assertEquals("S1", board.task("P-1-1-L2").orElseThrow().source());
        assertTrue(board.readyTasks().stream().noneMatch(x -> x.taskId().equals("P-1-1-L1")), "배정된 task 는 대기열에서 빠진다");
    }

    @Test
    void onlyReadyPlannedTasksCanBeAssigned() {
        assertThrows(IllegalStateException.class, () -> board.assign("P-1-1-L2", "AGV-B01", null), "leg 2 는 아직 출발 조건 미충족");
        board.assign("P-1-1-L1", "AGV-B01", "S1");
        assertThrows(IllegalStateException.class, () -> board.assign("P-1-1-L1", "AGV-B02", "S1"), "이미 배정됨");
        assertThrows(IllegalArgumentException.class, () -> board.assign("P-1-2-L1", "AGV-B02", null), "leg 1 은 목적 셀 필요");
        assertThrows(IllegalArgumentException.class, () -> board.assign("NOPE", "AGV-B02", "S1"));
    }

    @Test
    void oneAgvCannotHoldTwoTasks() {
        board.assign("P-1-1-L1", "AGV-B01", "S1");
        assertThrows(IllegalStateException.class, () -> board.assign("P-1-2-L1", "AGV-B01", "S4"));
        assertEquals(java.util.Set.of("AGV-B01"), board.busyAgvs());
        assertEquals("P-1-1-L1", board.activeTaskOf("AGV-B01").orElseThrow().taskId());
        assertTrue(board.activeTaskOf("AGV-B02").isEmpty());
    }

    // ---- 진행(가정 A-PRG: 위치·주행·order 완료로 추정)
    @Test
    void progressesToCompletedOneStepPerReport() {
        board.assign("P-1-1-L1", "AGV-B01", "S1");
        String id = "P-1-1-L1";
        assertEquals(TaskStatus.TO_PICKUP, board.onAgvProgress(at("AGV-B01", id, "P1", true, false)).orElseThrow().status());
        assertTrue(board.onAgvProgress(at("AGV-B01", id, "J1", true, false)).isEmpty(), "아직 출발지 도착 전");
        assertEquals(TaskStatus.LOADING, board.onAgvProgress(at("AGV-B01", id, "N_BF", false, false)).orElseThrow().status());
        assertTrue(board.onAgvProgress(at("AGV-B01", id, "N_BF", false, false)).isEmpty(), "정지 중이면 LOADING 유지");
        assertEquals(TaskStatus.TO_DROPOFF, board.onAgvProgress(at("AGV-B01", id, "N_BF", true, false)).orElseThrow().status());
        assertTrue(board.onAgvProgress(at("AGV-B01", id, "J2", true, false)).isEmpty());
        assertEquals(TaskStatus.UNLOADING, board.onAgvProgress(at("AGV-B01", id, "N_S1", false, false)).orElseThrow().status());
        assertTrue(board.onAgvProgress(at("AGV-B01", id, "N_S1", false, false)).isEmpty(), "order 가 끝나기 전엔 완료 아님");
        assertEquals(TaskStatus.COMPLETED, board.onAgvProgress(at("AGV-B01", id, "N_S1", false, true)).orElseThrow().status());
        assertTrue(board.busyAgvs().isEmpty(), "완료되면 AGV 가 풀린다");
    }

    @Test
    void arrivingAtTheDestinationDoesNotCompleteWithoutOrderFinished() {
        board.assign("P-1-1-L1", "AGV-B01", "S1");
        for (AgvProgress p : List.of(at("AGV-B01", "P-1-1-L1", "P1", true, false),
                at("AGV-B01", "P-1-1-L1", "N_BF", false, false), at("AGV-B01", "P-1-1-L1", "N_BF", true, false),
                at("AGV-B01", "P-1-1-L1", "N_S1", false, false))) {
            board.onAgvProgress(p);
        }
        assertEquals(TaskStatus.UNLOADING, board.task("P-1-1-L1").orElseThrow().status());
    }

    @Test
    void reportsOfOtherOrdersOrIdleAgvsAreIgnored() {
        board.assign("P-1-1-L1", "AGV-B01", "S1");
        assertTrue(board.onAgvProgress(at("AGV-B01", "OLD-ORDER", "N_BF", false, false)).isEmpty());
        assertTrue(board.onAgvProgress(at("AGV-B01", null, "N_BF", false, false)).isEmpty());
        assertTrue(board.onAgvProgress(at("AGV-B02", "P-1-1-L1", "N_BF", false, false)).isEmpty(), "다른 AGV 의 보고");
        assertEquals(TaskStatus.ASSIGNED, board.task("P-1-1-L1").orElseThrow().status());
    }

    // ---- 막힘 / 재개
    @Test
    void blockAndResumePreserveTheOriginalStage() {
        board.assign("P-1-1-L1", "AGV-B01", "S1");
        board.onAgvProgress(at("AGV-B01", "P-1-1-L1", "P1", true, false)); // TO_PICKUP
        List<Task> blocked = board.block("AGV-B01", "AGV_LOST");
        assertEquals(1, blocked.size());
        Task t = board.task("P-1-1-L1").orElseThrow();
        assertEquals(TaskStatus.BLOCKED, t.status());
        assertEquals("AGV_LOST", t.blockCause());
        assertEquals(Optional.of("AGV-B01"), Optional.of(t.agvId()), "막혀도 AGV 를 계속 점유");
        assertTrue(board.busyAgvs().contains("AGV-B01"));
        assertTrue(board.onAgvProgress(at("AGV-B01", "P-1-1-L1", "N_BF", false, false)).isEmpty(), "막힌 동안 진행하지 않는다");

        assertTrue(board.resume("AGV-B01", "OTHER_CAUSE").isEmpty(), "원인이 다르면 재개하지 않는다");
        assertEquals(1, board.resume("AGV-B01", "AGV_LOST").size());
        assertEquals(TaskStatus.TO_PICKUP, t.status());
        assertNull(t.blockCause());
    }

    @Test
    void blockingIsIdempotentAndOnlyAffectsRunningTasks() {
        board.assign("P-1-1-L1", "AGV-B01", "S1");
        assertEquals(1, board.block("AGV-B01", "AGV_LOST").size());
        assertTrue(board.block("AGV-B01", "AGV_LOST").isEmpty(), "이미 막힌 task 는 다시 바뀌지 않는다");
        assertTrue(board.block("AGV-B02", "AGV_LOST").isEmpty());
    }

    // ---- 취소 / 실패
    @Test
    void onlyPlannedTasksCanBeCancelled() {
        assertEquals(TaskStatus.CANCELLED, board.cancel("P-1-2-L2").status());
        board.assign("P-1-1-L1", "AGV-B01", "S1");
        assertThrows(IllegalStateException.class, () -> board.cancel("P-1-1-L1"));
        assertThrows(IllegalStateException.class, () -> board.cancel("P-1-2-L2"), "이미 취소됨");
    }

    @Test
    void failReleasesTheAgvAndTerminalTasksStayTerminal() {
        board.assign("P-1-1-L1", "AGV-B01", "S1");
        assertEquals(TaskStatus.FAILED, board.fail("P-1-1-L1", "AGV_ERROR").status());
        assertTrue(board.busyAgvs().isEmpty());
        assertThrows(IllegalStateException.class, () -> board.fail("P-1-1-L1", "again"));
    }

    // ---- 셀 점유(차 있으면 overflow 판단 근거)
    @Test
    void cellIsReservedFromAssignmentUntilTheCarLeavesForInspection() {
        assertTrue(board.reservedCells().isEmpty());
        board.assign("P-1-1-L1", "AGV-B01", "S1");
        assertEquals(java.util.Set.of("S1"), board.reservedCells(), "오는 중에도 예약");
        for (AgvProgress p : List.of(at("AGV-B01", "P-1-1-L1", "P1", true, false), at("AGV-B01", "P-1-1-L1", "N_BF", false, false),
                at("AGV-B01", "P-1-1-L1", "N_BF", true, false), at("AGV-B01", "P-1-1-L1", "N_S1", false, false),
                at("AGV-B01", "P-1-1-L1", "N_S1", false, true))) {
            board.onAgvProgress(p);
        }
        assertEquals(TaskStatus.COMPLETED, board.task("P-1-1-L1").orElseThrow().status());
        assertEquals(java.util.Set.of("S1"), board.reservedCells(), "leg 1 이 끝나도 차는 셀 안에 있다");

        board.onStep("V1", "S1", "END", "OK");
        board.assign("P-1-1-L2", "AGV-B02", null);
        assertEquals(java.util.Set.of("S1"), board.reservedCells(), "leg 2 AGV 가 오는 중에도 셀은 찬 상태");
        for (AgvProgress p : List.of(at("AGV-B02", "P-1-1-L2", "P2", true, false), at("AGV-B02", "P-1-1-L2", "N_S1", false, false),
                at("AGV-B02", "P-1-1-L2", "N_S1", true, false))) {
            board.onAgvProgress(p);
        }
        assertEquals(TaskStatus.TO_DROPOFF, board.task("P-1-1-L2").orElseThrow().status());
        assertTrue(board.reservedCells().isEmpty(), "차를 싣고 떠나면 셀이 비워진다");
    }
}
