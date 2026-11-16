package com.sfaas3.team3.fms.task.domain;

/**
 * task 진행 판단에 필요한 AGV 보고(VDA 5050 state 에서 뽑은 값). 순수 값 객체.
 *
 * @param orderFinished order 의 남은 노드/간선/액션이 없음(VDA state 의 nodeStates·edgeStates 비어 있음)
 */
public record AgvProgress(String agvId, String orderId, String lastNodeId, boolean driving, boolean orderFinished) {}
