package com.sfaas3.team3.fms.traffic.domain;

import static com.sfaas3.team3.fms.traffic.domain.ReservationTable.Need.corridor;
import static com.sfaas3.team3.fms.traffic.domain.ReservationTable.Need.node;
import static com.sfaas3.team3.fms.traffic.domain.ReservationTable.Need.zone;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sfaas3.team3.fms.traffic.domain.ReservationTable.Kind;
import com.sfaas3.team3.fms.traffic.domain.ReservationTable.Resource;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ReservationTableTest {

    /** 노드 용량: "PARK" 로 시작하는 노드만 3대, 나머지는 1대(실제 구현은 TrafficMap 이 준다). */
    private static int capacity(String nodeId) {
        return nodeId.startsWith("PARK") ? 3 : 1;
    }

    private final ReservationTable table = new ReservationTable(ReservationTableTest::capacity);

    // ---------------------------------------------------------------- 노드

    @Test
    void aNodeWithCapacityOneHasOneHolder() {
        assertTrue(table.acquireAll("A", List.of(node("X"))));
        assertFalse(table.canAcquire("B", List.of(node("X"))));
        assertEquals(Set.of("A"), table.blockers("B", List.of(node("X"))));
        assertEquals(Set.of("A"), table.holders(new Resource(Kind.NODE, "X")));
    }

    @Test
    void aMultiCapacityNodeAllowsSeveralHoldersUpToItsCapacity() {
        assertTrue(table.acquireAll("A", List.of(node("PARK1"))));
        assertTrue(table.acquireAll("B", List.of(node("PARK1"))));
        assertTrue(table.acquireAll("C", List.of(node("PARK1"))));
        assertFalse(table.canAcquire("D", List.of(node("PARK1"))));
        assertEquals(Set.of("A", "B", "C"), table.blockers("D", List.of(node("PARK1"))));
    }

    @Test
    void acquiringWhatYouAlreadyHoldIsAllowedAndKeepsOneHolder() {
        table.acquireAll("A", List.of(node("X")));
        assertTrue(table.canAcquire("A", List.of(node("X"))));
        assertTrue(table.acquireAll("A", List.of(node("X"))));
        assertEquals(Set.of("A"), table.holders(new Resource(Kind.NODE, "X")));
    }

    // ---------------------------------------------------------------- 구간(corridor): 방향 잠금

    @Test
    void sameDirectionMayFollowButOppositeDirectionWaits() {
        assertTrue(table.acquireAll("A", List.of(corridor("C1", "F"))));
        assertTrue(table.canAcquire("B", List.of(corridor("C1", "F"))));
        table.acquireAll("B", List.of(corridor("C1", "F")));
        assertFalse(table.canAcquire("C", List.of(corridor("C1", "B"))));
        assertEquals(Set.of("A", "B"), table.blockers("C", List.of(corridor("C1", "B"))));
        assertEquals(Optional.of("F"), table.directionOf(new Resource(Kind.CORRIDOR, "C1")));
    }

    @Test
    void theOppositeDirectionOpensOnlyAfterEveryHolderLeft() {
        table.acquireAll("A", List.of(corridor("C1", "F")));
        table.acquireAll("B", List.of(corridor("C1", "F")));
        table.releaseAll("A");
        assertFalse(table.canAcquire("C", List.of(corridor("C1", "B"))), "B 가 아직 안에 있다");
        table.releaseAll("B");
        assertTrue(table.acquireAll("C", List.of(corridor("C1", "B"))));
        assertEquals(Optional.of("B"), table.directionOf(new Resource(Kind.CORRIDOR, "C1")));
    }

    @Test
    void aLoneHolderMayTurnAroundInTheSameCorridor() {
        // 막다른 노드까지 갔다가 되돌아오는 경로(예: 픽업 스퍼)를 혼자 쓰는 경우
        table.acquireAll("A", List.of(corridor("SPUR", "F")));
        assertTrue(table.canAcquire("A", List.of(corridor("SPUR", "B"))));
        assertTrue(table.acquireAll("A", List.of(corridor("SPUR", "B"))));
        assertEquals(Optional.of("B"), table.directionOf(new Resource(Kind.CORRIDOR, "SPUR")));
    }

    @Test
    void aHolderCannotTurnAroundWhileAnotherFollowsIt() {
        table.acquireAll("A", List.of(corridor("C1", "F")));
        table.acquireAll("B", List.of(corridor("C1", "F")));
        assertFalse(table.canAcquire("A", List.of(corridor("C1", "B"))));
    }

    // ---------------------------------------------------------------- 통제 구역: 한 번에 한 대

    @Test
    void aZoneHasOneHolderAtATime() {
        assertTrue(table.acquireAll("A", List.of(zone("Z1"))));
        assertFalse(table.canAcquire("B", List.of(zone("Z1"))));
        assertTrue(table.canAcquire("A", List.of(zone("Z1"))));
        table.releaseAll("A");
        assertTrue(table.acquireAll("B", List.of(zone("Z1"))));
    }

    // ---------------------------------------------------------------- 한꺼번에 얻거나 하나도 못 얻는다

    @Test
    void acquireAllIsAllOrNothing() {
        table.acquireAll("A", List.of(node("BUSY")));
        boolean ok = table.acquireAll("B", List.of(node("FREE1"), node("BUSY"), zone("Z1")));
        assertFalse(ok);
        assertEquals(Set.of(), table.heldBy("B"), "하나라도 못 얻으면 아무것도 잡지 않는다");
        assertEquals(Set.of(), table.holders(new Resource(Kind.NODE, "FREE1")));
        assertEquals(Set.of(), table.holders(new Resource(Kind.ZONE, "Z1")));
    }

    @Test
    void firstBlockedReportsTheFirstUnavailableNeedInOrder() {
        table.acquireAll("A", List.of(zone("Z1")));
        table.acquireAll("C", List.of(node("N2")));
        Optional<ReservationTable.Need> first = table.firstBlocked("B", List.of(node("N1"), node("N2"), zone("Z1")));
        assertEquals(Optional.of(node("N2")), first);
        assertEquals(Set.of("A", "C"), table.blockers("B", List.of(node("N1"), node("N2"), zone("Z1"))));
    }

    // ---------------------------------------------------------------- 해제와 사실 반영

    @Test
    void releasingTwiceFreesOnceAndLeavesOthersAlone() {
        table.acquireAll("A", List.of(node("PARK1")));
        table.acquireAll("B", List.of(node("PARK1")));
        table.releaseAll("A");
        table.releaseAll("A");
        assertEquals(Set.of("B"), table.holders(new Resource(Kind.NODE, "PARK1")));
        assertEquals(Set.of(), table.heldBy("A"));
    }

    @Test
    void releasingAnUnknownAgvIsHarmless() {
        table.releaseAll("NOBODY");
        assertEquals(Set.of(), table.heldBy("NOBODY"));
    }

    @Test
    void replaceHoldingsKeepsExactlyTheGivenResources() {
        table.acquireAll("A", List.of(node("N1"), node("N2"), zone("Z1")));
        table.replaceHoldings("A", List.of(node("N2"), node("N3")));
        assertEquals(Set.of(new Resource(Kind.NODE, "N2"), new Resource(Kind.NODE, "N3")), table.heldBy("A"));
        assertEquals(Set.of(), table.holders(new Resource(Kind.NODE, "N1")));
        assertEquals(Set.of(), table.holders(new Resource(Kind.ZONE, "Z1")));
    }

    @Test
    void replaceHoldingsTwiceWithTheSameValueChangesNothing() {
        table.replaceHoldings("A", List.of(node("N1"), corridor("C1", "F")));
        table.replaceHoldings("A", List.of(node("N1"), corridor("C1", "F")));
        assertEquals(Set.of("A"), table.holders(new Resource(Kind.NODE, "N1")));
        assertEquals(Optional.of("F"), table.directionOf(new Resource(Kind.CORRIDOR, "C1")));
    }

    // ---------------------------------------------------------------- 잘못된 입력

    @Test
    void nullOrBlankInputsAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> table.acquireAll(null, List.of(node("X"))));
        assertThrows(IllegalArgumentException.class, () -> table.acquireAll(" ", List.of(node("X"))));
        assertThrows(IllegalArgumentException.class, () -> table.acquireAll("A", null));
        assertThrows(IllegalArgumentException.class, () -> table.canAcquire("A", java.util.Arrays.asList(node("X"), null)));
        assertThrows(IllegalArgumentException.class, () -> node(null));
        assertThrows(IllegalArgumentException.class, () -> corridor("C1", null));
        assertThrows(IllegalArgumentException.class, () -> zone(" "));
    }

    @Test
    void anEmptyNeedListIsAlwaysAcquirable() {
        assertTrue(table.canAcquire("A", List.of()));
        assertTrue(table.acquireAll("A", List.of()));
        assertEquals(Set.of(), table.heldBy("A"));
    }
}
