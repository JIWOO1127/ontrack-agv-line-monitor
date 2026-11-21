package com.sfaas3.team3.fms.mqtt;

import static org.junit.jupiter.api.Assertions.*;
import com.sfaas3.team3.fms.traffic.domain.ReservationTrafficManager;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** 점유 ON 에서 수동 재배정이 이어 보내는 order 도 점유(base/horizon)와 HARD pick/drop 을 유지한다. */
class ManualReassignTrafficTest {
    @Test void manualReassignOrderIsReservedWithFreshHardPickAndDrop() throws Exception {
        var f = new ManualReassignTest();
        f.setUp();
        var mapFixture = new TrafficHandlerTest();
        mapFixture.setUp();
        f.handler.setTraffic(new ReservationTrafficManager(mapFixture.mapOfWorld(), f.w.clock, Duration.ZERO, 1));
        f.setUpAssignedToOld();
        f.request("r1", ManualReassignTest.NEW);
        f.cancelFinishes(false);
        var orders = f.ordersTo(ManualReassignTest.NEW);
        assertFalse(orders.isEmpty(), f.results().toString());
        JsonNode o = orders.get(orders.size() - 1);
        JsonNode nodes = o.path("nodes");
        assertTrue(nodes.get(0).path("released").asBoolean());
        assertFalse(nodes.get(nodes.size() - 1).path("released").asBoolean(), "lookahead 1: horizon 이 있어야 한다: " + o);
        List<String> types = new ArrayList<>();
        List<String> ids = new ArrayList<>();
        nodes.forEach(n -> n.path("actions").forEach(a -> {
            types.add(a.path("actionType").asString());
            ids.add(a.path("actionId").asString());
        }));
        assertEquals(List.of("pick", "drop"), types, o.toString());
        assertFalse(ids.contains(ManualReassignTest.TASK + "-pick") || ids.contains(ManualReassignTest.TASK + "-drop"));
    }
}
