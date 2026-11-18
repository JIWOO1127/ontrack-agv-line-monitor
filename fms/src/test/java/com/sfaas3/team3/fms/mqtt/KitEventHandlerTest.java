package com.sfaas3.team3.fms.mqtt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sfaas3.team3.fms.TestWorld;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** T3-45: FMS 가 `equip/{id}/event` 의 키트 이벤트를 받아 셀·키트별 재고로 보관한다. */
class KitEventHandlerTest {
    TestWorld w;
    InMemoryMessageBus bus;
    FmsMqttHandler handler;

    @BeforeEach
    void setUp() {
        w = new TestWorld();
        bus = new InMemoryMessageBus();
        handler = new FmsMqttHandler(bus, w.board, w.fleet, w.dispatcher, VdaOrderBuilder.defaults(w.clock),
                new FmsMessages(w.clock), w.cells());
        handler.start();
    }

    static String consumed(String msgId, String ts, String equip, String kit, int stock) {
        return "{\"msg_id\":\"" + msgId + "\",\"ts\":\"" + ts + "\",\"equip_id\":\"" + equip
                + "\",\"event_type\":\"KIT_CONSUMED\",\"body_no\":\"B1\",\"kit_code\":\"" + kit + "\",\"stock\":" + stock + "}";
    }

    @Test
    void subscribesToEquipEventTopic() {
        bus.publish(Topics.equipEvent("S2-EQ1"), EquipEventParserTest.CONSUMED);
        assertEquals(5, handler.kitInventory().stock("S2", "KIT-S2").orElseThrow(), "구역은 설비 ID 앞부분");
    }

    @Test
    void suppliedEventOverwritesWithTheStockAfterSupply() {
        bus.publish(Topics.equipEvent("S2-EQ1"), EquipEventParserTest.CONSUMED);
        bus.publish(Topics.equipEvent("S2-EQ1"), EquipEventParserTest.SUPPLIED);
        assertEquals(8, handler.kitInventory().stock("S2", "KIT-S2").orElseThrow());
    }

    @Test
    void sameMessageTwiceIsCountedOnceAsDuplicate() {
        bus.publish(Topics.equipEvent("S2-EQ1"), EquipEventParserTest.CONSUMED);
        bus.publish(Topics.equipEvent("S2-EQ1"), EquipEventParserTest.CONSUMED);
        assertEquals(1, handler.duplicates());
        assertEquals(5, handler.kitInventory().stock("S2", "KIT-S2").orElseThrow());
    }

    @Test
    void olderEventArrivingLateDoesNotRollBackStock() {
        bus.publish(Topics.equipEvent("S2-EQ1"), consumed("a", "2026-11-16T10:00:10+09:00", "S2-EQ1", "KIT-S2", 4));
        bus.publish(Topics.equipEvent("S2-EQ1"), consumed("b", "2026-11-16T10:00:00+09:00", "S2-EQ1", "KIT-S2", 5));
        assertEquals(4, handler.kitInventory().stock("S2", "KIT-S2").orElseThrow());
    }

    @Test
    void nonKitEventsAreIgnoredWithoutCountingAsMalformed() {
        bus.publish(Topics.equipEvent("S2-EQ1"), "{\"msg_id\":\"f\",\"ts\":\"2026-11-16T10:15:30+09:00\","
                + "\"equip_id\":\"S2-EQ1\",\"event_type\":\"FAULT\",\"alarm_code\":\"EQ_FAULT\"}");
        assertEquals(0, handler.malformed());
        assertTrue(handler.kitInventory().stock("S2", "KIT-S2").isEmpty());
    }

    @Test
    void malformedKitEventIsCountedAndDoesNothing() {
        bus.publish(Topics.equipEvent("S2-EQ1"), EquipEventParserTest.CONSUMED.replace(",\"stock\":5", ""));
        bus.publish(Topics.equipEvent("S2-EQ1"), "not json");
        assertEquals(2, handler.malformed());
        assertTrue(handler.kitInventory().stock("S2", "KIT-S2").isEmpty());
    }

    @Test
    void sameKitInDifferentZonesIsKeptSeparately() {
        bus.publish(Topics.equipEvent("S4-EQ1"), consumed("a", "2026-11-16T10:00:00+09:00", "S4-EQ1", "KIT-S1", 2));
        bus.publish(Topics.equipEvent("S1-EQ1"), consumed("b", "2026-11-16T10:00:00+09:00", "S1-EQ1", "KIT-S1", 6));
        assertEquals(2, handler.kitInventory().stock("S4", "KIT-S1").orElseThrow());
        assertEquals(6, handler.kitInventory().stock("S1", "KIT-S1").orElseThrow());
    }
}
