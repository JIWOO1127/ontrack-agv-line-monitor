package com.sfaas3.team3.fms.task.domain;

import java.util.List;

/**
 * task 진행 판단에 필요한 AGV 보고(VDA 5050 state 에서 뽑은 값). 순수 값 객체.
 *
 * @param orderFinished order 의 남은 노드/간선/액션이 없음(VDA state 의 nodeStates·edgeStates 비어 있음)
 * @param loadIds       loads[].loadId. null 이면 모른다(이 경우 중간 단계 보정은 하지 않는다)
 * @param pendingNodes  nodeStates 에 남은 노드 ID. null 이면 모른다
 */
public record AgvProgress(String agvId, String orderId, String lastNodeId, boolean driving, boolean orderFinished,
                          List<String> loadIds, List<String> pendingNodes) {
    public AgvProgress(String agvId, String orderId, String lastNodeId, boolean driving, boolean orderFinished) {
        this(agvId, orderId, lastNodeId, driving, orderFinished, null, null);
    }
}
