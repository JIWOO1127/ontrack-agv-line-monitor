package com.sfaas3.team3.fms.task.domain;

import static com.sfaas3.team3.fms.TestWorld.item;
import static com.sfaas3.team3.fms.TestWorld.plan;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sfaas3.team3.fms.TestWorld;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** T3-45: 키트 공급 task 만들기와 같은 셀·키트 중복 방지. */
class TaskBoardKitSupplyTest {
    static final Instant T1 = Instant.parse("2026-11-16T01:00:00Z");
    TestWorld w;
    TaskBoard board;

    @BeforeEach
    void setUp() {
        w = new TestWorld();
        board = w.board;
    }

    Optional<Task> request(String zone, String kit, Instant at) {
        return board.requestKitSupply(zone, kit, 5, at, "ST-KT", "ST-" + zone + "-S");
    }

    @Test
    void createsAReadyPlannedKitSupplyTask() {
        Task t = request("S2", "KIT-S2", T1).orElseThrow();
        assertEquals(TaskType.KIT_SUPPLY, t.type());
        assertEquals(TaskStatus.PLANNED, t.status());
        assertTrue(t.ready(), "재고 부족이 곧 출발 조건");
        assertEquals("ST-KT", t.source());
        assertEquals("ST-S2-S", t.destination());
        assertEquals("S2", t.kitZone());
        assertEquals("KIT-S2", t.kitCode());
        assertEquals(5, t.qty());
        assertNull(t.planId());
        assertNull(t.vehicleNo());
        assertEquals(t.taskId(), board.task(t.taskId()).orElseThrow().taskId());
        assertTrue(board.readyTasks().contains(t));
    }

    @Test
    void taskIdIsDerivedFromTheTriggeringEvent() {
        Task t = request("S2", "KIT-S2", T1).orElseThrow();
        assertEquals("SUP-S2-KIT-S2-" + T1.toEpochMilli(), t.taskId());
    }

    @Test
    void doesNotCreateASecondOpenTaskForTheSameCellAndKit() {
        assertTrue(request("S2", "KIT-S2", T1).isPresent());
        assertTrue(request("S2", "KIT-S2", T1.plusSeconds(5)).isEmpty());
        assertEquals(1, board.tasks().size());
    }

    @Test
    void otherCellOrKitIsIndependent() {
        assertTrue(request("S2", "KIT-S2", T1).isPresent());
        assertTrue(request("S1", "KIT-S1", T1).isPresent());
        assertTrue(request("S4", "KIT-S1", T1).isPresent());
        assertTrue(request("S4", "KIT-S2", T1).isPresent());
        assertEquals(4, board.tasks().size());
    }

    @Test
    void afterTheTaskEndsANewOneCanBeCreated() {
        Task first = request("S2", "KIT-S2", T1).orElseThrow();
        board.fail(first.taskId(), "test");
        assertTrue(request("S2", "KIT-S2", T1.plusSeconds(60)).isPresent());
        assertEquals(2, board.tasks().size());
    }

    @Test
    void sameEventAgainDoesNotCreateAnotherEvenAfterTheTaskEnded() {
        Task first = request("S2", "KIT-S2", T1).orElseThrow();
        board.fail(first.taskId(), "test");
        assertTrue(request("S2", "KIT-S2", T1).isEmpty(), "같은 task_id 를 다시 만들지 않는다");
        assertEquals(1, board.tasks().size());
    }

    @Test
    void cancelledTaskIsNotOpen() {
        Task t = request("S2", "KIT-S2", T1).orElseThrow();
        board.cancel(t.taskId());
        assertTrue(request("S2", "KIT-S2", T1.plusSeconds(1)).isPresent(), "취소는 끝난 것");
    }

    @Test
    void kitTaskDoesNotBreakBodyTaskQueueOrdering() {
        board.applyPlan(plan("P1", 1, item(1, "CARGO", 2, 0)));
        request("S2", "KIT-S2", T1);
        assertFalse(board.readyTasks().isEmpty()); // 정렬에서 null planId 로 예외가 나지 않는다
        assertEquals(5, board.tasks().size());
    }

    @Test
    void bodyTasksStillReportBodyTransferType() {
        board.applyPlan(plan("P1", 1, item(1, "CARGO", 1, 0)));
        assertTrue(board.tasks().stream().allMatch(t -> t.type() == TaskType.BODY_TRANSFER));
    }
}
