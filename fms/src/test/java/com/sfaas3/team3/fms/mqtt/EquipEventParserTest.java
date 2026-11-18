package com.sfaas3.team3.fms.mqtt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sfaas3.team3.fms.mqtt.EquipEventParser.KitEvent;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/** T3-45: `equip/{id}/event`(§3.3) 중 키트 이벤트만 받는다. */
class EquipEventParserTest {
    static final String CONSUMED = "{\"msg_id\":\"m1\",\"ts\":\"2026-11-16T10:15:30.120+09:00\","
            + "\"equip_id\":\"S2-EQ1\",\"event_type\":\"KIT_CONSUMED\",\"body_no\":\"PV5-261116-0003\","
            + "\"kit_code\":\"KIT-S2\",\"stock\":5}";
    static final String SUPPLIED = "{\"msg_id\":\"m2\",\"ts\":\"2026-11-16T10:20:00+09:00\","
            + "\"equip_id\":\"S2-EQ1\",\"event_type\":\"KIT_SUPPLIED\",\"kit_code\":\"KIT-S2\",\"qty\":3,\"stock\":8}";

    @Test
    void parsesKitConsumed() {
        KitEvent e = EquipEventParser.parse(CONSUMED).orElseThrow();
        assertEquals("m1", e.msgId());
        assertEquals("S2-EQ1", e.equipId());
        assertEquals(KitEvent.Type.CONSUMED, e.type());
        assertEquals("KIT-S2", e.kitCode());
        assertEquals(5, e.stock());
        assertEquals(Instant.parse("2026-11-16T01:15:30.120Z"), e.ts());
    }

    @Test
    void parsesKitSupplied() {
        KitEvent e = EquipEventParser.parse(SUPPLIED).orElseThrow();
        assertEquals(KitEvent.Type.SUPPLIED, e.type());
        assertEquals(8, e.stock());
    }

    @Test
    void negativeStockIsAccepted() { // D-074: 시험 정책은 음수 재고를 허용한다
        KitEvent e = EquipEventParser.parse(CONSUMED.replace("\"stock\":5", "\"stock\":-2")).orElseThrow();
        assertEquals(-2, e.stock());
    }

    @Test
    void otherEventTypesAreIgnoredNotMalformed() {
        String judgment = "{\"msg_id\":\"m3\",\"ts\":\"2026-11-16T10:15:30+09:00\",\"equip_id\":\"S2-EQ2\","
                + "\"event_type\":\"JUDGMENT\",\"body_no\":\"B\",\"result\":\"OK\",\"ng_code\":null}";
        String fault = "{\"msg_id\":\"m4\",\"ts\":\"2026-11-16T10:15:30+09:00\",\"equip_id\":\"S2-EQ1\","
                + "\"event_type\":\"FAULT\",\"alarm_code\":\"EQ_FAULT\"}";
        assertTrue(EquipEventParser.parse(judgment).isEmpty());
        assertTrue(EquipEventParser.parse(fault).isEmpty());
    }

    @Test
    void missingOrBadFieldsAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> EquipEventParser.parse(CONSUMED.replace(",\"stock\":5", "")));
        assertThrows(IllegalArgumentException.class, () -> EquipEventParser.parse(CONSUMED.replace("\"kit_code\":\"KIT-S2\",", "")));
        assertThrows(IllegalArgumentException.class, () -> EquipEventParser.parse(CONSUMED.replace("\"msg_id\":\"m1\",", "")));
        assertThrows(IllegalArgumentException.class, () -> EquipEventParser.parse(CONSUMED.replace("\"stock\":5", "\"stock\":\"many\"")));
        assertThrows(IllegalArgumentException.class, () -> EquipEventParser.parse(CONSUMED.replace("2026-11-16T10:15:30.120+09:00", "어제")));
        assertThrows(IllegalArgumentException.class, () -> EquipEventParser.parse("[]"));
    }
}
