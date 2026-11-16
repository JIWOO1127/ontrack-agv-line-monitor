package com.sfaas3.team3.fms.mqtt;

import com.sfaas3.team3.fms.common.JsonSupport;
import com.sfaas3.team3.fms.fleet.domain.FleetRegistry.AgvReport;
import com.sfaas3.team3.fms.fleet.domain.FleetRegistry.ConnectionState;
import tools.jackson.databind.JsonNode;

/**
 * VDA 5050 state / connection 파서. <b>VDA 5050 표준 필드명</b>을 쓴다(계획이 "VDA 5050"이라고만 했고
 * interface.md 는 아직 못 봤다): state 의 orderId, lastNodeId, driving, batteryState.batteryCharge, errors,
 * nodeStates, edgeStates, actionStates / connection 의 connectionState.
 */
public final class VdaParser {
    private VdaParser() {}

    /**
     * @param agvId 토픽에서 뽑은 AGV ID(메시지의 serialNumber 와 다를 수 있어 토픽을 정본으로 한다)
     * @throws IllegalArgumentException JSON 이 아니거나 객체가 아닐 때
     */
    public static AgvReport parseState(String agvId, String json) {
        JsonNode n = readObject(json);
        String orderId = blankToNull(n.path("orderId").asString(null));
        String lastNode = blankToNull(n.path("lastNodeId").asString(null));
        boolean driving = n.path("driving").asBoolean(false);
        JsonNode charge = n.path("batteryState").path("batteryCharge");
        Double battery = charge.isNumber() ? charge.asDouble() : null;
        int errors = n.path("errors").isArray() ? n.path("errors").size() : 0;
        boolean finished = orderId != null && isEmpty(n, "nodeStates") && isEmpty(n, "edgeStates")
                && allFinished(n.path("actionStates"));
        return new AgvReport(agvId, orderId, lastNode, driving, battery, errors, finished);
    }

    public static ConnectionState parseConnection(String json) {
        String s = readObject(json).path("connectionState").asString("");
        try {
            return ConnectionState.valueOf(s);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("알 수 없는 connectionState: " + s);
        }
    }

    private static JsonNode readObject(String json) {
        return JsonSupport.readObject(json);
    }

    private static boolean isEmpty(JsonNode n, String f) {
        JsonNode v = n.get(f);
        return v == null || v.isNull() || (v.isArray() && v.isEmpty());
    }

    private static boolean allFinished(JsonNode actionStates) {
        if (!actionStates.isArray()) {
            return true;
        }
        for (JsonNode a : actionStates) {
            if (!"FINISHED".equals(a.path("actionStatus").asString())) {
                return false;
            }
        }
        return true;
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s;
    }
}
