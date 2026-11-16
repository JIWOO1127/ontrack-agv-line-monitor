package com.sfaas3.team3.fms.mqtt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sfaas3.team3.fms.TestWorld;
import com.sfaas3.team3.fms.mqtt.StatusParsers.EquipStatus;
import com.sfaas3.team3.fms.mqtt.StatusParsers.LineStatus;
import com.sfaas3.team3.fms.mqtt.VehicleEventParser.BodyRegistered;
import com.sfaas3.team3.fms.mqtt.VehicleEventParser.Step;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** vehicle/event, equip/status, line/BF/status 구독(interface.md §3.1·3.4·3.5). 예시는 팀 fixture 와 같은 파일. */
class InboundMessagesTest {
    static final Path FIXTURES = Path.of("..", "docs", "design", "fixtures");

    static String fixture(String name) throws IOException {
        return Files.readString(FIXTURES.resolve(name), StandardCharsets.UTF_8);
    }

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

    static String registered(String body, String planId, int seq) {
        return "{\"msg_id\":\"" + UUID.randomUUID() + "\",\"ts\":\"2026-11-16T10:00:00+09:00\","
                + "\"event_type\":\"BODY_REGISTERED\",\"body_no\":\"" + body + "\",\"spec\":\"CARGO\","
                + "\"plan_id\":\"" + planId + "\",\"plan_seq\":" + seq + "}";
    }

    static String step(String msgId, String body, String stepId, String phase, String result) {
        return "{\"msg_id\":\"" + msgId + "\",\"ts\":\"2026-11-16T10:00:00+09:00\",\"event_type\":\"STEP\","
                + "\"body_no\":\"" + body + "\",\"step_id\":\"" + stepId + "\",\"phase\":\"" + phase + "\","
                + "\"result\":" + (result == null ? "null" : "\"" + result + "\"") + ",\"ng_code\":null}";
    }

    static String equip(String equipId, String state, String body) {
        return "{\"msg_id\":\"" + UUID.randomUUID() + "\",\"ts\":\"2026-11-16T10:00:00+09:00\",\"equip_id\":\""
                + equipId + "\",\"state\":\"" + state + "\",\"current_body_no\":"
                + (body == null ? "null" : "\"" + body + "\"") + ",\"alarm_code\":null,\"source\":\"OPC_UA\"}";
    }

    void oneCarWaitingAtBf() {
        bus.publish(Topics.PLAN_RELEASED, FmsMqttHandlerTest.ONE_CAR_PLAN);
        bus.publish(Topics.agvState("AGV-B01"), "{\"orderId\":\"\",\"lastNodeId\":\"P1\",\"driving\":false,"
                + "\"batteryState\":{\"batteryCharge\":80.0},\"errors\":[],\"nodeStates\":[],\"edgeStates\":[],"
                + "\"actionStates\":[]}");
        bus.publish(Topics.VEHICLE_EVENT, registered("PV5-261116-0001", "PLAN-1", 1));
    }

    // ---- 파서 (팀 fixture)
    @Test
    void parsesTeamFixtures() throws IOException {
        BodyRegistered b = (BodyRegistered) VehicleEventParser.parse(fixture("vehicle-event-body-registered.json"));
        assertEquals("PV5-261116-0003", b.bodyNo());
        assertEquals("PLAN-261116-01", b.planId());
        assertEquals(3, b.planSeq());

        Step s = (Step) VehicleEventParser.parse(fixture("vehicle-event-step.json"));
        assertEquals("S2", s.stepId());
        assertEquals("END", s.phase());
        assertEquals("OK", s.result());

        EquipStatus e = StatusParsers.parseEquip(fixture("equip-status.json"));
        assertEquals("S2-EQ1", e.equipId());
        assertEquals("PV5-261116-0003", e.currentBodyNo());
        assertEquals(false, e.faulted());

        LineStatus l = StatusParsers.parseLine(fixture("line-status.json"));
        assertEquals("BF", l.zoneId());
        assertEquals(1, l.occupied());
        assertEquals(2, l.capacity());
    }

    @Test
    void rejectsUnknownEventTypeStateAndMissingFields() {
        assertThrows(IllegalArgumentException.class, () -> VehicleEventParser.parse(
                "{\"msg_id\":\"a\",\"event_type\":\"WHAT\",\"body_no\":\"B\"}"));
        assertThrows(IllegalArgumentException.class, () -> VehicleEventParser.parse(step("a", "B", "S1", "DONE", null)));
        assertThrows(IllegalArgumentException.class, () -> StatusParsers.parseEquip(equip("S1-EQ1", "BROKEN", null)));
        assertThrows(IllegalArgumentException.class, () -> VehicleEventParser.parse("{\"event_type\":\"STEP\"}"));
    }

    // ---- 핸들러
    @Test
    void stepArriveAtBfStartsTheTransferForARegisteredBody() throws Exception {
        oneCarWaitingAtBf();
        assertTrue(bus.publishedTo("uagv/v2/ontrack/+/order").isEmpty(), "BF 도착 전에는 출발하지 않는다");
        bus.publish(Topics.VEHICLE_EVENT, step(UUID.randomUUID().toString(), "PV5-261116-0001", "BF", "ARRIVE", null));
        assertEquals(1, bus.publishedTo("uagv/v2/ontrack/+/order").size());
        assertEquals(0, handler.malformed());
    }

    @Test
    void sameMsgIdTwiceIsHandledOnce() {
        oneCarWaitingAtBf();
        String arrive = step("dup-1", "PV5-261116-0001", "BF", "ARRIVE", null);
        bus.publish(Topics.VEHICLE_EVENT, arrive);
        bus.publish(Topics.VEHICLE_EVENT, arrive);
        assertEquals(1, bus.publishedTo("uagv/v2/ontrack/+/order").size());
        assertEquals(1, handler.duplicates());
    }

    @Test
    void malformedVehicleEventIsCountedAndDoesNothing() {
        bus.publish(Topics.VEHICLE_EVENT, "not json");
        bus.publish(Topics.VEHICLE_EVENT, "{\"msg_id\":\"x\",\"event_type\":\"STEP\"}");
        assertEquals(2, handler.malformed());
        assertTrue(bus.publishedTo(Topics.FMS_TASK).isEmpty());
    }

    @Test
    void faultedDefaultCellSendsTheCarToTheOverflowCell() throws Exception {
        bus.publish(Topics.equipStatus("S1-EQ1"), equip("S1-EQ1", "FAULT", null));
        oneCarWaitingAtBf();
        bus.publish(Topics.VEHICLE_EVENT, step(UUID.randomUUID().toString(), "PV5-261116-0001", "BF", "ARRIVE", null));
        String assignment = bus.publishedTo(Topics.FMS_ASSIGNMENT).get(0);
        assertTrue(assignment.contains("\"cell\":\"S4\""), assignment);
    }

    @Test
    void occupiedDefaultCellAlsoOverflows() {
        bus.publish(Topics.equipStatus("S1-EQ2"), equip("S1-EQ2", "RUN", "PV5-261116-0099"));
        oneCarWaitingAtBf();
        bus.publish(Topics.VEHICLE_EVENT, step(UUID.randomUUID().toString(), "PV5-261116-0001", "BF", "ARRIVE", null));
        assertTrue(bus.publishedTo(Topics.FMS_ASSIGNMENT).get(0).contains("\"cell\":\"S4\""));
    }

    @Test
    void lineStatusOfBfIsKept() throws IOException {
        assertNull(handler.bfStatus());
        bus.publish(Topics.lineStatus("BF"), fixture("line-status.json"));
        assertEquals(1, handler.bfStatus().occupied());
    }
}
