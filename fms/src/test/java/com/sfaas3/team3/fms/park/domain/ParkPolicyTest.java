package com.sfaas3.team3.fms.park.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sfaas3.team3.fms.masterdata.domain.MasterData.AgvType;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class ParkPolicyTest {
    static final Instant T0 = Instant.parse("2026-11-16T01:00:00Z");
    final ParkPolicy p = new ParkPolicy(Duration.ofSeconds(10), Map.of("A", "HA", "B", "HB"),
            Map.of("A", AgvType.BODY, "B", AgvType.PARTS));

    @Test
    void dueOnlyAfterTheConditionHeldForTheWholeWait() {
        assertFalse(p.due("A", true, T0));
        assertFalse(p.due("A", true, T0.plusSeconds(9)));
        assertTrue(p.due("A", true, T0.plusSeconds(10)));
    }

    @Test
    void oneFalseStartsTheWaitOver() {
        p.due("A", true, T0);
        assertFalse(p.due("A", false, T0.plusSeconds(8)));
        assertFalse(p.due("A", true, T0.plusSeconds(9)));
        assertFalse(p.due("A", true, T0.plusSeconds(18)));
        assertTrue(p.due("A", true, T0.plusSeconds(19)));
    }

    @Test
    void sentStartsTheWaitOverAndAgvsAreIndependent() {
        p.due("A", true, T0);
        p.due("B", true, T0.plusSeconds(5));
        assertTrue(p.due("A", true, T0.plusSeconds(10)));
        p.sent("A");
        assertFalse(p.due("A", true, T0.plusSeconds(11)), "보낸 뒤에는 처음부터");
        assertFalse(p.due("B", true, T0.plusSeconds(14)));
        assertTrue(p.due("B", true, T0.plusSeconds(15)));
    }

    @Test
    void homeAndTypeLookups() {
        assertEquals(Optional.of("HA"), p.homeOf("A"));
        assertEquals(Optional.empty(), p.homeOf("X"));
        assertEquals(Optional.of(AgvType.PARTS), p.typeOf("B"));
    }

    @Test
    void zeroWaitIsDueAtOnceAndNegativeIsRejected() {
        ParkPolicy now = new ParkPolicy(Duration.ZERO, Map.of("A", "HA"), Map.of());
        assertTrue(now.due("A", true, T0));
        assertThrows(IllegalArgumentException.class,
                () -> new ParkPolicy(Duration.ofSeconds(-1), Map.of(), Map.of()));
    }
}
