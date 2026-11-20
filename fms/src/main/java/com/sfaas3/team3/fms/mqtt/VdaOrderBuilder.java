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

    // ------------------------------------------------------------------ 점유(T3-42): base/horizon·HARD 액션
    /**
     * 노드에 붙는 HARD pick/drop 액션(병합된 시뮬레이터 문서 agv-order-execution.md 형식).
     *
     * @param nodeIndex 경로에서 이 액션이 붙는 노드의 위치
     * @param loadType  BODY 또는 KIT
     */
    public record NodeAction(int nodeIndex, String actionId, String actionType, String loadId, String loadType) {
        public NodeAction {
            if (nodeIndex < 0) {
                throw new IllegalArgumentException("nodeIndex 는 0 이상이어야 한다");
            }
            if (actionId == null || actionId.isBlank() || actionType == null || actionType.isBlank()
                    || loadId == null || loadId.isBlank() || loadType == null || loadType.isBlank()) {
                throw new IllegalArgumentException("액션에는 actionId·actionType·loadId·loadType 이 필요하다");
            }
        }

        public static NodeAction pick(int nodeIndex, String actionId, String loadId, String loadType) {
            return new NodeAction(nodeIndex, actionId, "pick", loadId, loadType);
        }

        public static NodeAction drop(int nodeIndex, String actionId, String loadId, String loadType) {
            return new NodeAction(nodeIndex, actionId, "drop", loadId, loadType);
        }
    }

    /**
     * 처음부터 base(앞 releasedCount 개 노드, released=true)와 horizon(나머지, released=false)을 담은 order.
     * 간선의 released 는 도착 노드와 같다. 기존 {@link #build(String, String, List, long)}는 바꾸지 않았다.
     *
     * @param releasedCount 확정한 노드 수(1..경로 길이)
     */
    public synchronized String build(String agvId, String taskId, List<String> nodePath, long orderUpdateId,
            int releasedCount, List<NodeAction> actions) {
        return compose(agvId, taskId, nodePath, orderUpdateId, 0, releasedCount, actions, 0);
    }

    /**
     * 취소 뒤 같은 AGV 에서 이어가는 order 를 점유의 base/horizon 으로 낸다(첫 노드의 sequenceId 는 {@code firstSequenceId}).
     * 액션 id 는 취소로 FAILED 가 된 옛 액션과 겹치지 않는 것을 넘겨야 한다.
     */
    public synchronized String buildResume(String agvId, String taskId, List<String> nodePath, long orderUpdateId,
            int firstSequenceId, int releasedCount, List<NodeAction> actions) {
        return compose(agvId, taskId, nodePath, orderUpdateId, 0, releasedCount, actions, firstSequenceId);
    }

    /**
     * 같은 orderId 의 더 높은 orderUpdateId 로 보내는 갱신: <b>기존 마지막 확정 노드(앵커)부터의 suffix</b>.
     * 앵커의 nodeId·sequenceId·actions 는 처음 order 와 같게 다시 담는다(경로·액션 목록은 처음과 같은 것을 넘긴다).
     *
     * @param anchorIndex   이전 order 의 마지막 확정 노드 위치(= 이전 releasedCount - 1)
     * @param releasedCount 이번에 확정하는 노드 수(앵커보다 커야 앵커가 확정 범위 안이다)
     */
    public synchronized String update(String agvId, String taskId, List<String> nodePath, long orderUpdateId,
            int anchorIndex, int releasedCount, List<NodeAction> actions) {
        if (anchorIndex < 0 || anchorIndex >= releasedCount) {
            throw new IllegalArgumentException("앵커는 확정 범위 안이어야 한다: " + anchorIndex + " / " + releasedCount);
        }
        return compose(agvId, taskId, nodePath, orderUpdateId, anchorIndex, releasedCount, actions, 0);
    }

    /** {@link #update(String, String, List, long, int, int, List)} 인데 경로의 첫 노드 sequenceId 가 {@code firstSequenceId}인 order(취소 뒤 이어 보낸 order)용. */
    public synchronized String update(String agvId, String taskId, List<String> nodePath, long orderUpdateId,
            int anchorIndex, int releasedCount, List<NodeAction> actions, int firstSequenceId) {
        if (anchorIndex < 0 || anchorIndex >= releasedCount) {
            throw new IllegalArgumentException("앵커는 확정 범위 안이어야 한다: " + anchorIndex + " / " + releasedCount);
        }
        return compose(agvId, taskId, nodePath, orderUpdateId, anchorIndex, releasedCount, actions, firstSequenceId);
    }

    private String compose(String agvId, String taskId, List<String> nodePath, long orderUpdateId, int from,
            int releasedCount, List<NodeAction> actions, int seqBase) {
        if (nodePath == null || nodePath.isEmpty()) {
            throw new IllegalArgumentException("경로가 비어 있다");
        }
        if (releasedCount < 1 || releasedCount > nodePath.size()) {
            throw new IllegalArgumentException("확정 노드 수는 1 이상 경로 길이 이하여야 한다: " + releasedCount);
        }
        if (actions == null) {
            throw new IllegalArgumentException("actions 가 null 이다");
        }
        for (NodeAction a : actions) {
            if (a == null || a.nodeIndex() >= nodePath.size()) {
                throw new IllegalArgumentException("경로에 없는 노드의 액션이다");
            }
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
        for (int i = from; i < nodePath.size(); i++) {
            ObjectNode n = nodes.addObject();
            n.put("nodeId", nodePath.get(i));
            n.put("sequenceId", seqBase + 2 * i);
            n.put("released", i < releasedCount);
            ArrayNode acts = n.putArray("actions");
            for (NodeAction a : actions) {
                if (a.nodeIndex() == i) {
                    ObjectNode an = acts.addObject();
                    an.put("actionId", a.actionId());
                    an.put("actionType", a.actionType());
                    an.put("blockingType", "HARD");
                    ArrayNode params = an.putArray("actionParameters");
                    ObjectNode p1 = params.addObject();
                    p1.put("key", "loadId");
                    p1.put("value", a.loadId());
                    ObjectNode p2 = params.addObject();
                    p2.put("key", "loadType");
                    p2.put("value", a.loadType());
                }
            }
            if (i > from) {
                ObjectNode e = edges.addObject();
                e.put("edgeId", nodePath.get(i - 1) + "->" + nodePath.get(i));
                e.put("sequenceId", seqBase + 2 * i - 1);
                e.put("released", i < releasedCount);
                e.put("startNodeId", nodePath.get(i - 1));
                e.put("endNodeId", nodePath.get(i));
                e.putArray("actions");
            }
        }
        return o.toString();
    }
}
