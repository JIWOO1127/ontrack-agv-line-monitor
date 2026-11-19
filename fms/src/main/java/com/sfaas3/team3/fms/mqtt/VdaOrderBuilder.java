package com.sfaas3.team3.fms.mqtt;

import com.sfaas3.team3.fms.common.JsonSupport;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import java.time.Clock;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 경로 → VDA 5050 order. `orderId` = `task_id`(T3-10 §2). 노드·간선만 담는다.
 *
 * <p>미확정(interface.md §3 확인 필요): 적재/하역 같은 <b>액션</b>(actions 는 비어 있음), 간선 ID 형식
 * (지금은 "{from}->{to}" — 기준정보 edges 의 ID 로 교체), 프로토콜 version 값(기본 "2.1.0", 계약 §3.9).
 */
public final class VdaOrderBuilder {
    /** 계약 §3.9: UTC `YYYY-MM-DDTHH:mm:ss.ffZ`. */
    private static final DateTimeFormatter TS =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC);

    private final Clock clock;
    private final String version;
    private final String manufacturer;
    private final Map<String, Long> headerIds = new HashMap<>();
    private final Map<String, Long> instantHeaderIds = new HashMap<>();

    public VdaOrderBuilder(Clock clock, String version, String manufacturer) {
        this.clock = clock;
        this.version = version;
        this.manufacturer = manufacturer;
    }

    public static VdaOrderBuilder defaults(Clock clock) {
        return new VdaOrderBuilder(clock, "2.1.0", "ontrack");
    }

    /** instantActions 한 건. 정지·재개·취소 하나씩 보내며 blockingType 은 HARD(VDA 5050 2.1). */
    public synchronized String instantAction(String agvId, String actionId, String actionType) {
        long headerId = instantHeaderIds.merge(agvId, 1L, Long::sum);
        ObjectNode o = JsonSupport.newObject();
        o.put("headerId", headerId);
        o.put("timestamp", TS.format(clock.instant()));
        o.put("version", version);
        o.put("manufacturer", manufacturer);
        o.put("serialNumber", agvId);
        ObjectNode a = o.putArray("actions").addObject();
        a.put("actionId", actionId);
        a.put("actionType", actionType);
        a.put("blockingType", "HARD");
        return o.toString();
    }

    public synchronized String build(String agvId, String taskId, List<String> nodePath) {
        return build(agvId, taskId, nodePath, 0);
    }

    /**
     * 취소 뒤 같은 AGV 에서 이어가는 order(interface.md §3.9 규칙 3). 첫 노드는 AGV 의 현재 노드이고
     * 그 sequenceId 는 state 의 lastNodeSequenceId, 이후 간선 +1, 노드 +2 로 이어간다(0 으로 되돌리지 않는다).
     */
    public synchronized String buildResume(String agvId, String taskId, List<String> nodePath, long orderUpdateId,
            int firstSequenceId) {
        if (nodePath.isEmpty()) {
            throw new IllegalArgumentException("경로가 비어 있다");
        }
        long headerId = headerIds.merge(agvId, 1L, Long::sum);
        ObjectNode o = JsonSupport.newObject();
        o.put("headerId", headerId);
        o.put("timestamp", TS.format(clock.instant()));
        o.put("version", version);
        o.put("manufacturer", manufacturer);
        o.put("serialNumber", agvId);
        o.put("orderId", taskId);
        o.put("orderUpdateId", orderUpdateId);
        ArrayNode nodes = o.putArray("nodes");
        ArrayNode edges = o.putArray("edges");
        for (int i = 0; i < nodePath.size(); i++) {
            ObjectNode n = nodes.addObject();
            n.put("nodeId", nodePath.get(i));
            n.put("sequenceId", firstSequenceId + 2 * i);
            n.put("released", true);
            n.putArray("actions");
            if (i > 0) {
                ObjectNode e = edges.addObject();
                e.put("edgeId", nodePath.get(i - 1) + "->" + nodePath.get(i));
                e.put("sequenceId", firstSequenceId + 2 * i - 1);
                e.put("released", true);
                e.put("startNodeId", nodePath.get(i - 1));
                e.put("endNodeId", nodePath.get(i));
                e.putArray("actions");
            }
        }
        return o.toString();
    }

    /** @param orderUpdateId 재배정이면 기존 시도보다 큰 값(0 은 첫 시도) */
    public synchronized String build(String agvId, String taskId, List<String> nodePath, long orderUpdateId) {
        if (nodePath.isEmpty()) {
            throw new IllegalArgumentException("경로가 비어 있다");
        }
        long headerId = headerIds.merge(agvId, 1L, Long::sum);
        ObjectNode o = JsonSupport.newObject();
        o.put("headerId", headerId);
        o.put("timestamp", TS.format(clock.instant()));
        o.put("version", version);
        o.put("manufacturer", manufacturer);
        o.put("serialNumber", agvId);
        o.put("orderId", taskId);
        o.put("orderUpdateId", orderUpdateId);
        ArrayNode nodes = o.putArray("nodes");
        ArrayNode edges = o.putArray("edges");
        for (int i = 0; i < nodePath.size(); i++) {
            ObjectNode n = nodes.addObject();
            n.put("nodeId", nodePath.get(i));
            n.put("sequenceId", 2 * i);
            n.put("released", true);
            n.putArray("actions");
            if (i > 0) {
                ObjectNode e = edges.addObject();
                e.put("edgeId", nodePath.get(i - 1) + "->" + nodePath.get(i));
                e.put("sequenceId", 2 * i - 1);
                e.put("released", true);
                e.put("startNodeId", nodePath.get(i - 1));
                e.put("endNodeId", nodePath.get(i));
                e.putArray("actions");
            }
        }
        return o.toString();
    }
}
