package com.sfaas3.team3.fms.mqtt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sfaas3.team3.fms.fleet.domain.FleetRegistry.AgvReport;
import org.junit.jupiter.api.Test;

/** state 의 actionStates: instantActions 결과는 읽되 order 완료 판정에는 쓰지 않는다. */
class VdaParserActionsTest {
    static String state(String actions, String errors) {
        return "{\"orderId\":\"T1\",\"lastNodeId\":\"N1\",\"driving\":false,\"paused\":true,"
                + "\"loads\":[{\"loadId\":\"B\"}],\"errors\":[" + errors + "],\"nodeStates\":[],\"edgeStates\":[],"
                + "\"actionStates\":[" + actions + "]}";
    }

    @Test
    void instantActionResultsDoNotBlockOrderCompletion() {
        String failedCancel = "{\"actionId\":\"c1\",\"actionType\":\"cancelOrder\",\"actionStatus\":\"FAILED\"}";
        AgvReport r = VdaParser.parseState("AGV-B01", state(failedCancel, ""));
        assertTrue(r.orderFinished(), "FAILED 인 취소 결과가 있어도 order 는 끝난 것으로 본다");
        assertTrue(r.routeEmpty());
        assertTrue(r.paused());
        assertTrue(r.loaded());
    }

    @Test
    void anUnfinishedOrderActionStillBlocksCompletion() {
        String load = "{\"actionId\":\"a1\",\"actionType\":\"pick\",\"actionStatus\":\"RUNNING\"}";
        assertFalse(VdaParser.parseState("AGV-B01", state(load, "")).orderFinished());
    }

    @Test
    void failedActionsCarryTheErrorTypeThatReferencesThem() {
        String act = "{\"actionId\":\"c1\",\"actionType\":\"cancelOrder\",\"actionStatus\":\"FAILED\"}";
        String err = "{\"errorType\":\"noOrderToCancel\",\"errorReferences\":"
                + "[{\"referenceKey\":\"actionId\",\"referenceValue\":\"c1\"}]}";
        AgvReport r = VdaParser.parseState("AGV-B01", state(act, err));
        assertEquals(1, r.actions().size());
        assertEquals("noOrderToCancel", r.actions().get(0).errorType());
        assertEquals("c1", r.actions().get(0).actionId());
    }
}
