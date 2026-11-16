package com.sfaas3.team3.fms.task.domain;

import static com.sfaas3.team3.fms.TestWorld.item;
import static com.sfaas3.team3.fms.TestWorld.plan;
import static org.junit.jupiter.api.Assertions.*;

import com.sfaas3.team3.fms.TestWorld;
import com.sfaas3.team3.fms.task.domain.Plan.PlanItem;
import com.sfaas3.team3.fms.task.domain.TaskBoard.PlanResult;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** S03: 계획 → PLANNED task, 같은 것이 두 번 와도 task 하나, 차체 번호 연결, 출발 시점. */
class TaskBoardPlanTest {
    final TestWorld w = new TestWorld();
    final TaskBoard board = w.board;

    // ---- 정상: 계획 예시(T3-10 §5)와 같은 모양
    @Test
    void planCreatesTwoPlannedTasksPerCar() {
        PlanResult r = board.applyPlan(plan("PLAN-261116-01", 1, item(1, "CARGO", 6, 0), item(2, "PASSENGER", 2, 0)));
        assertFalse(r.ignored());
        assertEquals((6 + 2) * 2, r.created().size(), "차 한 대에 task 두 건");
        assertEquals(16, board.tasks().size());
        assertTrue(board.tasks().stream().allMatch(t -> t.status() == TaskStatus.PLANNED));
        assertEquals(16, new HashSet<>(board.tasks().stream().map(Task::taskId).toList()).size(), "task ID 유일");

        Task l1 = board.task("PLAN-261116-01-1-1-L1").orElseThrow();
        Task l2 = board.task("PLAN-261116-01-1-1-L2").orElseThrow();
        assertEquals(1, l1.leg());
        assertEquals("BF", l1.source());
        assertNull(l1.destination(), "목적 셀은 배차 때 정한다");
        assertEquals(2, l2.leg());
        assertNull(l2.source());
        assertEquals("Q1", l2.destination());
        assertEquals("CARGO", l1.spec());
        assertFalse(l1.ready());
        assertNull(l1.agvId());
    }

    @Test
    void everyChangeProducesAnEventWithIncreasingSequence() {
        board.applyPlan(plan("P", 1, item(1, "CARGO", 1, 0)));
        List<TaskEvent> ev = board.events();
        assertEquals(2, ev.size());
        assertEquals("TASK_PLANNED", ev.get(0).type());
        assertEquals(1L, ev.get(0).seq());
        assertEquals(2L, ev.get(1).seq());
        assertEquals(2, board.drainChanged().size());
        assertTrue(board.drainChanged().isEmpty(), "발행 후 비워진다");
    }

    // ---- 같은 것이 두 번
    @Test
    void samePlanTwiceOverwritesInsteadOfCreatingAgain() {
        Plan p = plan("P", 1, item(1, "CARGO", 2, 0));
        board.applyPlan(p);
        int events = board.events().size();
        PlanResult again = board.applyPlan(p);
        assertTrue(again.ignored());
        assertEquals(4, board.tasks().size());
        assertEquals(events, board.events().size(), "아무 이벤트도 없다");
    }

    @Test
    void overwriteUpdatesUnstartedUnitsAndAddsNewOnes() {
        board.applyPlan(plan("P", 1, item(1, "CARGO", 2, 0)));
        PlanResult r = board.applyPlan(plan("P", 2, item(1, "PASSENGER", 3, 5)));
        assertFalse(r.ignored());
        assertEquals(2, r.created().size(), "3대로 늘어 한 대분(2건) 추가");
        assertEquals(4, r.updated().size(), "기존 2대는 사양·우선순위 갱신");
        assertEquals(6, board.tasks().size());
        assertTrue(board.tasks().stream().allMatch(t -> t.spec().equals("PASSENGER") && t.priority() == 5));
    }

    @Test
    void overwriteCancelsRemovedUnitsButKeepsLinkedOnes() {
        board.applyPlan(plan("P", 1, item(1, "CARGO", 3, 0)));
        board.registerBody("P", 1, "PV5-0001"); // unit 1 연결
        PlanResult r = board.applyPlan(plan("P", 2, item(1, "CARGO", 1, 0)));
        assertEquals(4, r.cancelled().size(), "unit 2,3 취소");
        assertEquals(TaskStatus.PLANNED, board.task("P-1-1-L1").orElseThrow().status(), "연결된 unit 1 은 유지");
        assertEquals(TaskStatus.CANCELLED, board.task("P-1-2-L1").orElseThrow().status());
        assertEquals(TaskStatus.CANCELLED, board.task("P-1-3-L2").orElseThrow().status());

        PlanResult removed = board.applyPlan(plan("P", 3)); // 항목 전부 삭제
        assertTrue(removed.cancelled().isEmpty(), "차가 연결된 unit 은 계획이 바뀌어도 취소하지 않는다");
        assertEquals(TaskStatus.PLANNED, board.task("P-1-1-L1").orElseThrow().status());
    }

    @Test
    void overwriteDoesNotTouchUnitsThatAlreadyStarted() {
        board.applyPlan(plan("P", 1, item(1, "CARGO", 1, 0)));
        board.registerBody("P", 1, "V1");
        board.onStep("V1", "BF", "ARRIVE", null);
        board.applyPlan(plan("P", 2, item(1, "PASSENGER", 1, 9)));
        Task l1 = board.task("P-1-1-L1").orElseThrow();
        assertEquals("CARGO", l1.spec(), "출발 조건이 충족된 task 는 계획으로 바꾸지 않는다");
        assertEquals(0, l1.priority());
    }

    @Test
    void olderPlanVersionIsIgnored() {
        board.applyPlan(plan("P", 3, item(1, "CARGO", 1, 0)));
        PlanResult r = board.applyPlan(plan("P", 2, item(1, "CARGO", 5, 0)));
        assertTrue(r.ignored());
        assertEquals(2, board.tasks().size());
    }

    @Test
    void differentPlansAreIndependent() {
        board.applyPlan(plan("A", 1, item(1, "CARGO", 1, 0)));
        board.applyPlan(plan("B", 1, item(1, "CARGO", 1, 0)));
        assertEquals(4, board.tasks().size());
    }

    // ---- 차체 번호 연결 (BODY_REGISTERED)
    @Test
    void bodyRegistrationLinksUnitsInOrder() {
        board.applyPlan(plan("P", 1, item(1, "CARGO", 2, 0)));
        assertEquals("P-1-1-L1", board.registerBody("P", 1, "PV5-0001").orElseThrow().taskId());
        assertEquals("P-1-2-L1", board.registerBody("P", 1, "PV5-0002").orElseThrow().taskId());
        assertEquals("PV5-0001", board.task("P-1-1-L1").orElseThrow().vehicleNo());
        assertEquals("PV5-0001", board.task("P-1-1-L2").orElseThrow().vehicleNo(), "두 task 모두 같은 차");
        assertEquals("PV5-0002", board.task("P-1-2-L2").orElseThrow().vehicleNo());
    }

    @Test
    void sameVehicleEventTwiceStillMeansOneTask() {
        board.applyPlan(plan("P", 1, item(1, "CARGO", 2, 0)));
        Task first = board.registerBody("P", 1, "PV5-0001").orElseThrow();
        int events = board.events().size();
        Task again = board.registerBody("P", 1, "PV5-0001").orElseThrow();
        assertSame(first, again);
        assertEquals(events, board.events().size());
        assertNull(board.task("P-1-2-L1").orElseThrow().vehicleNo(), "두 번째 unit 을 소모하지 않는다");
        assertEquals(4, board.tasks().size());
    }

    @Test
    void registrationWithoutAMatchingUnitIsEmpty() {
        board.applyPlan(plan("P", 1, item(1, "CARGO", 1, 0)));
        assertEquals(Optional.empty(), board.registerBody("NOPE", 1, "V1"));
        assertEquals(Optional.empty(), board.registerBody("P", 9, "V2"));
        assertTrue(board.registerBody("P", 1, "V3").isPresent());
        assertEquals(Optional.empty(), board.registerBody("P", 1, "V4"), "qty 를 넘는 등록은 연결할 unit 이 없다");
    }

    // ---- 출발 시점 (안 A)
    @Test
    void leg1ReleasesWhenTheVehicleArrivesAtBf() {
        board.applyPlan(plan("P", 1, item(1, "CARGO", 1, 0)));
        board.registerBody("P", 1, "V1");
        assertTrue(board.onStep("V1", "M5", "ARRIVE", null).isEmpty(), "BF 가 아닌 단계는 무시");
        assertTrue(board.onStep("V1", "BF", "START", null).isEmpty(), "ARRIVE 가 아닌 phase 는 무시");
        List<Task> released = board.onStep("V1", "BF", "ARRIVE", null);
        assertEquals(1, released.size());
        assertEquals("P-1-1-L1", released.get(0).taskId());
        assertTrue(released.get(0).ready());
        assertEquals(TaskStatus.PLANNED, released.get(0).status(), "출발 조건이 충족돼도 배정 전까지 PLANNED");
        assertFalse(board.task("P-1-1-L2").orElseThrow().ready());
    }

    @Test
    void duplicateStepEventReleasesOnlyOnce() {
        board.applyPlan(plan("P", 1, item(1, "CARGO", 1, 0)));
        board.registerBody("P", 1, "V1");
        assertEquals(1, board.onStep("V1", "BF", "ARRIVE", null).size());
        int events = board.events().size();
        assertTrue(board.onStep("V1", "BF", "ARRIVE", null).isEmpty());
        assertEquals(events, board.events().size());
        assertEquals(1, board.readyTasks().size());
    }

    @Test
    void stepOfAnUnregisteredVehicleDoesNothing() {
        board.applyPlan(plan("P", 1, item(1, "CARGO", 1, 0)));
        assertTrue(board.onStep("UNKNOWN", "BF", "ARRIVE", null).isEmpty());
        assertTrue(board.readyTasks().isEmpty());
    }

    @Test
    void leg2ReleasesOnlyWhenTheCellStepEndsWithOk() {
        board.applyPlan(plan("P", 1, item(1, "CARGO", 1, 0)));
        board.registerBody("P", 1, "V1");
        board.onStep("V1", "BF", "ARRIVE", null);
        board.assign("P-1-1-L1", "AGV-B01", "S1"); // leg 1 이 S1 을 목적지로 잡음

        assertTrue(board.onStep("V1", "S1", "START", null).isEmpty());
        assertTrue(board.onStep("V1", "S1", "END", "NG").isEmpty(), "NG 면 셀 안에서 재작업 — 기다린다");
        assertTrue(board.onStep("V1", "S2", "END", "OK").isEmpty(), "다른 셀의 단계는 무시");
        List<Task> released = board.onStep("V1", "S1", "END", "OK");
        assertEquals(1, released.size());
        Task l2 = released.get(0);
        assertEquals("P-1-1-L2", l2.taskId());
        assertEquals("S1", l2.source(), "leg 2 출발지는 차가 있는 셀");
        assertEquals("Q1", l2.destination());
        assertTrue(board.onStep("V1", "S1", "END", "OK").isEmpty(), "같은 이벤트 두 번 → 한 번만");
    }

    @Test
    void readyQueueIsOrderedByPriorityThenPlannedStart() {
        Instant early = Instant.parse("2026-11-16T10:00:00Z");
        Instant late = Instant.parse("2026-11-16T11:00:00Z");
        board.applyPlan(plan("P", 1, new PlanItem(1, "CARGO", 1, late, 0), new PlanItem(2, "CARGO", 1, early, 0),
                new PlanItem(3, "CARGO", 1, null, 0), new PlanItem(4, "CARGO", 1, null, 7)));
        for (int seq = 1; seq <= 4; seq++) {
            board.registerBody("P", seq, "V" + seq);
            board.onStep("V" + seq, "BF", "ARRIVE", null);
        }
        assertEquals(List.of("P-4-1-L1", "P-2-1-L1", "P-1-1-L1", "P-3-1-L1"),
                board.readyTasks().stream().map(Task::taskId).toList(),
                "우선순위 높은 것 먼저, 같으면 예정 시각 빠른 것, 예정 시각 없으면 뒤");
    }
}
