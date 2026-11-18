package com.sfaas3.team3.fms.mqtt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sfaas3.team3.fms.TestWorld;
import com.sfaas3.team3.fms.masterdata.domain.MasterData.KitPolicy;
import com.sfaas3.team3.fms.task.domain.Task;
import com.sfaas3.team3.fms.task.domain.TaskStatus;
import com.sfaas3.team3.fms.task.domain.TaskType;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** T3-45: KIT_CONSUMED 로 재고가 기준 이하가 되면 KIT_SUPPLY task 를 만든다. 같은 셀·키트에는 하나만. */
class KitSupplyTriggerTest {
    static final JsonMapper JSON = JsonMapper.builder().build();
    static final List<KitPolicy> POLICIES = List.of(
            new KitPolicy("S2", "KIT-S2", 6, 8, 3, 5),
            new KitPolicy("S4", "KIT-S1", 0, 4, 1, 2));

    TestWorld w;
    InMemoryMessageBus bus;
    FmsMqttHandler handler;

    @BeforeEach
    void setUp() {
        w = new TestWorld();
        bus = new InMemoryMessageBus();
        handler = new FmsMqttHandler(bus, w.board, w.fleet, w.dispatcher, VdaOrderBuilder.defaults(w.clock),
                new FmsMessages(w.clock), w.cells(),
                (zone, kit) -> POLICIES.stream().filter(p -> p.zoneId().equals(zone) && p.kitCode().equals(kit)).findFirst());
        handler.start();
    }

    int n = 0;

    void consumed(String equip, String kit, int stock, String ts) {
        bus.publish(Topics.equipEvent(equip), KitEventHandlerTest.consumed("m" + (n++), ts, equip, kit, stock));
    }

    List<Task> kitTasks() {
        return w.board.tasks().stream().filter(t -> t.type() == TaskType.KIT_SUPPLY).toList();
    }

    @Test
    void aboveReorderPointCreatesNothing() {
        consumed("S2-EQ1", "KIT-S2", 4, "2026-11-16T10:00:00+09:00");
        assertTrue(kitTasks().isEmpty());
    }

    @Test
    void atReorderPointCreatesOneSupplyTaskFromKittingToTheCell() throws Exception {
        consumed("S2-EQ1", "KIT-S2", 3, "2026-11-16T10:00:00+09:00");
        assertEquals(1, kitTasks().size());
        Task t = kitTasks().get(0);
        assertEquals("ST-KT", t.source());
        assertEquals("ST-S2-S", t.destination());
        assertEquals(5, t.qty(), "한 번에 공급하는 수량 = 정책 supply_qty");
        assertEquals(TaskStatus.PLANNED, t.status());
        JsonNode msg = JSON.readTree(bus.publishedTo(Topics.FMS_TASK).get(0));
        assertEquals("KIT_SUPPLY", msg.get("type").asString());
        assertEquals("KIT-S2", msg.get("kit_code").asString());
        assertEquals(5, msg.get("qty").asInt());
        assertEquals("ST-KT", msg.get("from_station").asString());
        assertEquals("ST-S2-S", msg.get("to_station").asString());
        assertTrue(msg.get("plan_id").isNull() && msg.get("plan_seq").isNull() && msg.get("leg").isNull()
                && msg.get("body_no").isNull(), "백엔드는 0 이나 빈 값을 거부한다(null 만 허용)");
    }

    @Test
    void keepsOneTaskWhileStockKeepsFalling() {
        consumed("S2-EQ1", "KIT-S2", 3, "2026-11-16T10:00:00+09:00");
        consumed("S2-EQ1", "KIT-S2", 2, "2026-11-16T10:01:00+09:00");
        consumed("S2-EQ1", "KIT-S2", 1, "2026-11-16T10:02:00+09:00");
        assertEquals(1, kitTasks().size());
    }

    @Test
    void sameMessageTwiceCreatesOneTask() {
        String m = KitEventHandlerTest.consumed("dup", "2026-11-16T10:00:00+09:00", "S2-EQ1", "KIT-S2", 3);
        bus.publish(Topics.equipEvent("S2-EQ1"), m);
        bus.publish(Topics.equipEvent("S2-EQ1"), m);
        assertEquals(1, kitTasks().size());
    }

    @Test
    void negativeStockStillTriggers() {
        consumed("S4-EQ1", "KIT-S1", -1, "2026-11-16T10:00:00+09:00");
        assertEquals(1, kitTasks().size());
        assertEquals("ST-S4-S", kitTasks().get(0).destination());
    }

    @Test
    void lateOlderEventDoesNotTriggerAnything() {
        consumed("S2-EQ1", "KIT-S2", 5, "2026-11-16T10:00:10+09:00");
        consumed("S2-EQ1", "KIT-S2", 2, "2026-11-16T10:00:00+09:00");
        assertTrue(kitTasks().isEmpty(), "현재 재고는 5 로 남는다");
    }

    @Test
    void suppliedEventNeverCreatesATask() {
        bus.publish(Topics.equipEvent("S2-EQ1"), "{\"msg_id\":\"s\",\"ts\":\"2026-11-16T10:00:00+09:00\","
                + "\"equip_id\":\"S2-EQ1\",\"event_type\":\"KIT_SUPPLIED\",\"kit_code\":\"KIT-S2\",\"qty\":1,\"stock\":2}");
        assertTrue(kitTasks().isEmpty());
    }

    @Test
    void unknownZoneKitCombinationIsIgnored() {
        consumed("S1-EQ1", "KIT-S9", 0, "2026-11-16T10:00:00+09:00");
        assertTrue(kitTasks().isEmpty());
        assertEquals(1, handler.ignored());
    }

    @Test
    void afterTheTaskEndsLowStockCreatesANewOne() {
        consumed("S2-EQ1", "KIT-S2", 3, "2026-11-16T10:00:00+09:00");
        w.board.fail(kitTasks().get(0).taskId(), "test");
        consumed("S2-EQ1", "KIT-S2", 2, "2026-11-16T10:05:00+09:00");
        assertEquals(2, kitTasks().size());
    }

    @Test
    void bodyAgvIsNeverUsedForAKitTask() {
        w.idleAt("AGV-B01", "N_BF");
        consumed("S2-EQ1", "KIT-S2", 3, "2026-11-16T10:00:00+09:00");
        handler.tick();
        Task t = kitTasks().get(0);
        assertEquals(TaskStatus.PLANNED, t.status(), "부품 AGV 배정은 다음 단계. 차체 AGV 에는 절대 가지 않는다");
        assertEquals(Optional.empty(), Optional.ofNullable(t.agvId()));
        assertFalse(bus.publishedTo("uagv/v2/ontrack/+/order").stream().anyMatch(p -> p.contains(t.taskId())));
    }

    @Test
    void withoutPolicyLookupNothingIsCreated() {
        InMemoryMessageBus b2 = new InMemoryMessageBus();
        FmsMqttHandler h2 = new FmsMqttHandler(b2, w.board, w.fleet, w.dispatcher, VdaOrderBuilder.defaults(w.clock),
                new FmsMessages(w.clock), w.cells());
        h2.start();
        b2.publish(Topics.equipEvent("S2-EQ1"), KitEventHandlerTest.consumed("x", "2026-11-16T10:00:00+09:00", "S2-EQ1", "KIT-S2", 0));
        assertTrue(kitTasks().isEmpty());
    }
}
