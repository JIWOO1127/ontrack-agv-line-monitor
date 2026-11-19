package com.sfaas3.team3.fms.mqtt;

import com.sfaas3.team3.fms.common.JsonSupport;
import com.sfaas3.team3.fms.fleet.domain.FleetRegistry.AgvReport;
import com.sfaas3.team3.fms.fleet.domain.FleetRegistry.ConnectionState;
import com.sfaas3.team3.fms.fleet.domain.FleetRegistry.ActionResult;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import tools.jackson.databind.JsonNode;

/**
 * VDA 5050 state / connection 파서. <b>VDA 5050 표준 필드명</b>을 쓴다(계획이 "VDA 5050"이라고만 했고
 * interface.md 는 아직 못 봤다): state 의 orderId, lastNodeId, driving, batteryState.batteryCharge, errors,
 * nodeStates, edgeStates, actionStates / connection 의 connectionState.
 */
public final class VdaParser {
    /** FMS 가 instantActions 로 보내는 종류. 이 결과는 order 작업 완료 판정에 쓰지 않는다. */
    private static final Set<String> INSTANT_TYPES = Set.of("startPause", "stopPause", "cancelOrder");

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
        boolean routeEmpty = isEmpty(n, "nodeStates") && isEmpty(n, "edgeStates");
        boolean finished = orderId != null && routeEmpty && allFinished(n.path("actionStates"));
        boolean paused = n.path("paused").asBoolean(false);
        boolean loaded = n.path("loads").isArray() && !n.path("loads").isEmpty();
        return new AgvReport(agvId, orderId, lastNode, driving, battery, errors, finished,
                actionResults(n), paused, loaded, routeEmpty, pendingNodes(n), loadIds(n));
    }

    /** loads[].loadId (비어 있지 않은 것만). loads 필드가 없거나 배열이 아니면 모르는 것(null). */
    private static List<String> loadIds(JsonNode n) {
        if (!n.path("loads").isArray()) {
            return null;
        }
        List<String> out = new ArrayList<>();
        for (JsonNode l : n.path("loads")) {
            String id = blankToNull(l.path("loadId").asString(null));
            if (id != null) {
                out.add(id);
            }
        }
        return out;
    }

    /** nodeStates 에 남은 노드 ID(순서대로). nodeStates 가 없거나 배열이 아니면 null(경로 미확인. 빈 경로와 다르다). */
    private static List<String> pendingNodes(JsonNode n) {
        if (!n.path("nodeStates").isArray()) {
            return null;
        }
        List<String> out = new ArrayList<>();
        for (JsonNode ns : n.path("nodeStates")) {
            String id = blankToNull(ns.path("nodeId").asString(null));
            if (id != null) {
                out.add(id);
            }
        }
        return out;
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

    /** actionStates 를 읽는다. 실패한 줄에는 errors 의 errorReferences 로 이어진 errorType 을 붙인다. */
    private static List<ActionResult> actionResults(JsonNode n) {
        List<ActionResult> out = new ArrayList<>();
        JsonNode actions = n.path("actionStates");
        if (!actions.isArray()) {
            return out;
        }
        for (JsonNode a : actions) {
            String id = blankToNull(a.path("actionId").asString(null));
            if (id == null) {
                continue;
            }
            out.add(new ActionResult(id, a.path("actionType").asString(""), a.path("actionStatus").asString(""),
                    errorTypeOf(n.path("errors"), id)));
        }
        return out;
    }

    private static String errorTypeOf(JsonNode errors, String actionId) {
        if (!errors.isArray()) {
            return null;
        }
        for (JsonNode e : errors) {
            for (JsonNode ref : e.path("errorReferences")) {
                if ("actionId".equals(ref.path("referenceKey").asString())
                        && actionId.equals(ref.path("referenceValue").asString())) {
                    return blankToNull(e.path("errorType").asString(null));
                }
            }
        }
        return null;
    }

    /** order 의 액션이 모두 끝났는가. instantActions(정지·재개·취소) 결과 줄은 건너뛴다. */
    private static boolean allFinished(JsonNode actionStates) {
        if (!actionStates.isArray()) {
            return true;
        }
        for (JsonNode a : actionStates) {
            if (INSTANT_TYPES.contains(a.path("actionType").asString(""))) {
                continue;
            }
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
