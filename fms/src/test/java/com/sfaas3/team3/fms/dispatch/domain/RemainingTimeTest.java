package com.sfaas3.team3.fms.dispatch.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sfaas3.team3.fms.dispatch.domain.Dispatcher.Assignment;
import com.sfaas3.team3.fms.dispatch.domain.Dispatcher.AssignmentReason;
import com.sfaas3.team3.fms.task.domain.TaskStatus;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 남은 작업 시간. 경로 A -6- B -6- C(출발지) -20- D(도착지), 빈 차 1.2 m/s·적재 1.0 m/s. */
class RemainingTimeTest {
    final Assignment a = new Assignment(null, "AGV-B01", AssignmentReason.NEAREST, List.of("A", "B", "C", "D"),
            12.0, "S1", 20.0, List.of(0.0, 6.0, 12.0, 32.0), 2);
    final RemainingTime rt = new RemainingTime(a, 1.2, 1.0);

    @Test
    void atAssignmentIsPickupTimePlusCarryTime() {
        assertEquals(30, rt.atAssignment()); // 12/1.2 + 20/1.0
    }

    @Test
    void shrinksAsTheAgvPassesNodesOnTheWayToPickup() {
        assertEquals(30, rt.at(TaskStatus.ASSIGNED, "A").getAsInt());
        assertEquals(25, rt.at(TaskStatus.TO_PICKUP, "B").getAsInt()); // 6/1.2 + 20
        assertEquals(20, rt.at(TaskStatus.TO_PICKUP, "C").getAsInt());
    }

    @Test
    void loadingLeavesOnlyTheCarry() {
        assertEquals(20, rt.at(TaskStatus.LOADING, "C").getAsInt());
    }

    @Test
    void carryingCountsLoadedDistanceToTheDropoff() {
        assertEquals(20, rt.at(TaskStatus.TO_DROPOFF, "C").getAsInt());
        assertEquals(0, rt.at(TaskStatus.TO_DROPOFF, "D").getAsInt());
        assertEquals(0, rt.at(TaskStatus.UNLOADING, "D").getAsInt());
    }

    @Test
    void unknownWhenThePositionOrStatusCannotBeUsed() {
        assertTrue(rt.at(TaskStatus.TO_PICKUP, "Z").isEmpty(), "경로에 없는 노드");
        assertTrue(rt.at(TaskStatus.TO_PICKUP, null).isEmpty());
        assertTrue(rt.at(TaskStatus.TO_PICKUP, "D").isEmpty(), "출발지를 지난 뒤에는 TO_PICKUP 이 아니다");
        assertTrue(rt.at(TaskStatus.TO_DROPOFF, "A").isEmpty(), "출발지 전 노드");
        assertTrue(rt.at(TaskStatus.BLOCKED, "B").isEmpty());
    }

    @Test
    void aNodePassedTwiceIsReadFromTheLegTheTaskIsIn() {
        // P -3- J -4- C(출발지) -4- J -10- D : J 를 가는 길과 돌아오는 길에서 두 번 지난다
        Assignment b = new Assignment(null, "AGV-B01", AssignmentReason.NEAREST, List.of("P", "J", "C", "J", "D"),
                7.0, "S1", 14.0, List.of(0.0, 3.0, 7.0, 11.0, 21.0), 2);
        RemainingTime r = new RemainingTime(b, 1.0, 1.0);
        assertEquals(18, r.at(TaskStatus.TO_PICKUP, "J").getAsInt()); // 앞 J: 4 + 14
        assertEquals(10, r.at(TaskStatus.TO_DROPOFF, "J").getAsInt()); // 뒤 J: 10
    }
}
