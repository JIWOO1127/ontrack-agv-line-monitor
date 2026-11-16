package com.sfaas3.team3.fms.cell.domain;

import static org.junit.jupiter.api.Assertions.*;

import com.sfaas3.team3.fms.cell.domain.CellSelector.CellChoice;
import com.sfaas3.team3.fms.cell.domain.CellSelector.CellStatus;
import com.sfaas3.team3.fms.cell.domain.CellSelector.Reason;
import com.sfaas3.team3.fms.masterdata.domain.MasterData.SpecRule;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

class CellSelectorTest {
    final CellSelector sel = new CellSelector();
    final SpecRule cargo = new SpecRule("CARGO", "S1", "S4");

    static Function<String, CellStatus> status(Map<String, CellStatus> m) {
        return id -> m.getOrDefault(id, new CellStatus(id, false, false));
    }

    @Test
    void defaultCellWhenUsable() {
        assertEquals(Optional.of(new CellChoice("S1", Reason.DEFAULT)), sel.choose(cargo, status(Map.of())));
    }

    @Test
    void overflowWhenDefaultIsOccupied() {
        var s = status(Map.of("S1", new CellStatus("S1", false, true)));
        assertEquals(Optional.of(new CellChoice("S4", Reason.OVERFLOW_OCCUPIED)), sel.choose(cargo, s));
    }

    @Test
    void overflowWithFaultReasonWhenDefaultIsFaulted() {
        var s = status(Map.of("S1", new CellStatus("S1", true, false)));
        assertEquals(Optional.of(new CellChoice("S4", Reason.OVERFLOW_FAULT)), sel.choose(cargo, s));
    }

    @Test
    void faultedAndOccupiedDefaultStillCountsAsFault() {
        var s = status(Map.of("S1", new CellStatus("S1", true, true)));
        assertEquals(Reason.OVERFLOW_FAULT, sel.choose(cargo, s).orElseThrow().reason());
    }

    @Test
    void waitsWhenNeitherCellIsUsable() {
        var both = status(Map.of("S1", new CellStatus("S1", false, true), "S4", new CellStatus("S4", true, false)));
        assertTrue(sel.choose(cargo, both).isEmpty());
    }

    @Test
    void aSpecWithoutAnyCellNeverSelectsOne() {
        // 셀 단계가 없는 사양(CHASSIS)의 default_cell 은 null. 예외 없이 "선택 없음"이어야 한다.
        assertTrue(sel.choose(new SpecRule("CHASSIS", null, null), status(Map.of())).isEmpty());
        assertTrue(sel.choose(new SpecRule("CHASSIS", null, "S4"), status(Map.of())).isEmpty());
    }

    @Test
    void noOverflowCellMeansOnlyTheDefaultIsEverUsed() {
        SpecRule chassis = new SpecRule("CHASSIS", "S4", null);
        assertEquals("S4", sel.choose(chassis, status(Map.of())).orElseThrow().cellId());
        assertTrue(sel.choose(chassis, status(Map.of("S4", new CellStatus("S4", false, true)))).isEmpty());
        assertTrue(sel.choose(new SpecRule("X", "S1", " "), status(Map.of("S1", new CellStatus("S1", true, false)))).isEmpty());
        assertTrue(sel.choose(new SpecRule("X", "S1", "S1"), status(Map.of("S1", new CellStatus("S1", true, false)))).isEmpty());
    }
}
