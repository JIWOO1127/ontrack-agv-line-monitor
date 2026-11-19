package com.sfaas3.team3.fms.charge.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.sfaas3.team3.fms.charge.domain.ChargeSettings.Charger;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** T3-44: 충전 설정 값 객체. 값은 외부(기준정보)에서 받으며 잘못된 값은 만들 때 거절한다. */
class ChargeSettingsTest {
    static final List<Charger> CHARGERS = List.of(new Charger("ST-CHB-1", "CH-B"), new Charger("ST-CHB-2", "CH-B"));

    @Test
    void keepsTheValuesItWasGiven() {
        ChargeSettings s = new ChargeSettings(25, 70, CHARGERS);
        assertEquals(25, s.entryPct());
        assertEquals(70, s.releasePct());
        assertEquals(2, s.chargers().size());
    }

    @Test
    void releaseMustBeGreaterThanEntry() {
        assertThrows(IllegalArgumentException.class, () -> new ChargeSettings(20, 20, CHARGERS), "같으면 안 된다");
        assertThrows(IllegalArgumentException.class, () -> new ChargeSettings(80, 20, CHARGERS));
    }

    @Test
    void rejectsValuesOutOfRangeOrNotNumbers() {
        assertThrows(IllegalArgumentException.class, () -> new ChargeSettings(-1, 80, CHARGERS));
        assertThrows(IllegalArgumentException.class, () -> new ChargeSettings(20, 100.5, CHARGERS));
        assertThrows(IllegalArgumentException.class, () -> new ChargeSettings(Double.NaN, 80, CHARGERS));
        assertThrows(IllegalArgumentException.class, () -> new ChargeSettings(20, Double.POSITIVE_INFINITY, CHARGERS));
    }

    @Test
    void rejectsMissingOrDuplicateChargers() {
        assertThrows(IllegalArgumentException.class, () -> new ChargeSettings(20, 80, null));
        assertThrows(IllegalArgumentException.class, () -> new ChargeSettings(20, 80,
                List.of(new Charger("ST-CHB-1", "CH-B"), new Charger("ST-CHB-1", "CH-B"))));
        assertThrows(IllegalArgumentException.class, () -> new Charger("", "CH-B"));
        assertThrows(IllegalArgumentException.class, () -> new Charger("ST-CHB-1", null));
    }

    @Test
    void noChargersIsAllowed() {
        assertEquals(0, new ChargeSettings(20, 80, List.of()).chargers().size());
    }

    @Test
    void chargersAreCopiedSoLaterChangesDoNotLeakIn() {
        ArrayList<Charger> list = new ArrayList<>(CHARGERS);
        ChargeSettings s = new ChargeSettings(20, 80, list);
        list.clear();
        assertEquals(2, s.chargers().size());
    }
}
