package com.sfaas3.team3.fms.charge.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sfaas3.team3.fms.charge.domain.ChargeSettings.Charger;
import java.util.List;
import java.util.OptionalDouble;
import org.junit.jupiter.api.Test;

/** T3-44: 존별 충전기 점유. 충전기 수를 넘기지 않고, 같은 AGV 가 두 번 잡아도 한 자리만 쓴다. */
class ChargerPoolTest {
    static final Charger B1 = new Charger("ST-CHB-1", "CH-B");
    static final Charger B2 = new Charger("ST-CHB-2", "CH-B");
    static final Charger A1 = new Charger("ST-CHA-1", "CH-A");
    static final Charger A2 = new Charger("ST-CHA-2", "CH-A");

    final ChargerPool pool = new ChargerPool(List.of(B1, B2, A1, A2));

    static ChargerPool.Distance flat() {
        return (agv, c) -> OptionalDouble.of(10);
    }

    @Test
    void reservesTheNearestFreeCharger() {
        ChargerPool.Distance d = (agv, c) -> OptionalDouble.of(c.stationId().equals("ST-CHB-2") ? 3 : 9);
        assertEquals("ST-CHB-2", pool.reserve("AGV-B01", "CH-B", d).orElseThrow().stationId());
    }

    @Test
    void tieGoesToTheLowerStationId() {
        assertEquals("ST-CHB-1", pool.reserve("AGV-B01", "CH-B", flat()).orElseThrow().stationId());
        assertEquals("ST-CHB-2", pool.reserve("AGV-B02", "CH-B", flat()).orElseThrow().stationId());
    }

    @Test
    void sameAgvReservingTwiceKeepsOneSlot() {
        Charger first = pool.reserve("AGV-B01", "CH-B", flat()).orElseThrow();
        Charger again = pool.reserve("AGV-B01", "CH-B", flat()).orElseThrow();
        assertEquals(first, again);
        assertEquals(1, pool.occupied("CH-B"));
    }

    @Test
    void isFullWhenEveryChargerOfTheZoneIsTaken() {
        pool.reserve("AGV-B01", "CH-B", flat());
        assertFalse(pool.isFull("CH-B"));
        pool.reserve("AGV-B02", "CH-B", flat());
        assertTrue(pool.isFull("CH-B"));
        assertTrue(pool.reserve("AGV-B03", "CH-B", flat()).isEmpty(), "충전기 수를 넘지 않는다");
        assertEquals(2, pool.occupied("CH-B"));
    }

    @Test
    void zonesAreIndependent() {
        pool.reserve("AGV-B01", "CH-B", flat());
        pool.reserve("AGV-B02", "CH-B", flat());
        assertTrue(pool.reserve("AGV-P01", "CH-A", flat()).isPresent(), "차체가 차도 부품 충전기는 비어 있다");
        assertEquals(1, pool.occupied("CH-A"));
    }

    @Test
    void unreachableChargerIsSkipped() {
        ChargerPool.Distance d = (agv, c) -> c.stationId().equals("ST-CHB-1") ? OptionalDouble.empty() : OptionalDouble.of(50);
        assertEquals("ST-CHB-2", pool.reserve("AGV-B01", "CH-B", d).orElseThrow().stationId());
        ChargerPool.Distance none = (agv, c) -> OptionalDouble.empty();
        assertTrue(pool.reserve("AGV-B02", "CH-B", none).isEmpty());
    }

    @Test
    void releaseFreesTheSlotAndIsHarmlessTwice() {
        pool.reserve("AGV-B01", "CH-B", flat());
        assertTrue(pool.release("AGV-B01"));
        assertFalse(pool.release("AGV-B01"));
        assertEquals(0, pool.occupied("CH-B"));
        assertTrue(pool.chargerOf("AGV-B01").isEmpty());
    }

    @Test
    void unknownZoneHasNoChargers() {
        assertTrue(pool.reserve("AGV-X", "CH-Z", flat()).isEmpty());
        assertTrue(pool.isFull("CH-Z"), "충전기가 없으면 자리가 없다");
    }
}
