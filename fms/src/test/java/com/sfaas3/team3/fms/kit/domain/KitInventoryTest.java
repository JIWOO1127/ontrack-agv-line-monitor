package com.sfaas3.team3.fms.kit.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import org.junit.jupiter.api.Test;

/** T3-45: 셀·키트별 현재 재고. 이벤트의 `stock`을 그대로 쓰고 다시 계산하지 않는다. */
class KitInventoryTest {
    static final Instant T0 = Instant.parse("2026-11-16T01:00:00Z");

    @Test
    void unknownCombinationIsEmpty() {
        assertTrue(new KitInventory().stock("S2", "KIT-S2").isEmpty());
    }

    @Test
    void recordsStockAsReported() {
        KitInventory inv = new KitInventory();
        assertTrue(inv.update("S2", "KIT-S2", 5, T0));
        assertEquals(5, inv.stock("S2", "KIT-S2").orElseThrow());
        assertTrue(inv.update("S2", "KIT-S2", 8, T0.plusSeconds(10)), "보충도 잔량으로 덮어쓴다");
        assertEquals(8, inv.stock("S2", "KIT-S2").orElseThrow());
    }

    @Test
    void olderEventDoesNotOverwriteNewerStock() {
        KitInventory inv = new KitInventory();
        inv.update("S2", "KIT-S2", 4, T0.plusSeconds(10));
        assertFalse(inv.update("S2", "KIT-S2", 9, T0), "늦게 도착한 옛 이벤트");
        assertEquals(4, inv.stock("S2", "KIT-S2").orElseThrow());
    }

    @Test
    void sameTimestampKeepsTheFirstOne() {
        KitInventory inv = new KitInventory();
        inv.update("S2", "KIT-S2", 4, T0);
        assertFalse(inv.update("S2", "KIT-S2", 3, T0));
        assertEquals(4, inv.stock("S2", "KIT-S2").orElseThrow());
    }

    @Test
    void kitsInTheSameZoneAreCountedSeparately() {
        KitInventory inv = new KitInventory();
        inv.update("S4", "KIT-S1", 2, T0);
        inv.update("S4", "KIT-S2", 7, T0);
        assertEquals(2, inv.stock("S4", "KIT-S1").orElseThrow());
        assertEquals(7, inv.stock("S4", "KIT-S2").orElseThrow());
    }

    @Test
    void negativeStockIsKept() {
        KitInventory inv = new KitInventory();
        inv.update("S4", "KIT-S1", -1, T0);
        assertEquals(-1, inv.stock("S4", "KIT-S1").orElseThrow());
    }
}
