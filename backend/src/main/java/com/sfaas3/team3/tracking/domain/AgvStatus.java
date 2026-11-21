package com.sfaas3.team3.tracking.domain;

import com.sfaas3.team3.tracking.dto.AgvStateMessage.AgvError;
import com.sfaas3.team3.tracking.dto.AgvStateMessage.Load;
import java.time.Instant;
import java.util.List;

/**
 * AGV 한 대의 현재 상태. 위치 이력은 남기지 않고 현재 값만 둔다 (decision D-011).
 *
 * @param x              위치 x(m). 위치를 안 보냈으면 null (y, theta도 같음)
 * @param remainingNodes 남은 주문 노드 수(nodeStates 개수). null이면 모름: 메시지에 없었거나, 재시작 복구 뒤 아직 못 받음
 *                       (DB에는 저장하지 않는다, decision D-064). remainingEdges도 같음
 * @param commLost       state가 5초 동안 안 옴
 * @param lastReceivedAt 마지막으로 받은 시각 (M8 시각). 통신 끊김 판정에 쓴다
 * @param nextNodeId     다음에 닿을 주문 노드(nodeStates 중 sequenceId가 가장 작은 것). 남은 노드가 없거나 모르면 null.
 *                       remainingNodes처럼 DB에는 저장하지 않는다(T3-98, 복귀 중 AGV의 BF까지 시간)
 */
public record AgvStatus(
        String agvId,
        Double x,
        Double y,
        Double theta,
        String lastNodeId,
        boolean driving,
        double batteryCharge,
        String orderId,
        List<Load> loads,
        List<AgvError> errors,
        Integer remainingNodes,
        Integer remainingEdges,
        boolean commLost,
        long lastHeaderId,
        Instant lastTs,
        Instant lastReceivedAt,
        String nextNodeId) {

    public AgvStatus {
        loads = List.copyOf(loads);
        errors = List.copyOf(errors);
    }

    /** 다음 노드를 모르는 곳(복구·시험 등)에서 쓰는 생성자. nextNodeId는 null */
    public AgvStatus(String agvId, Double x, Double y, Double theta, String lastNodeId, boolean driving,
                     double batteryCharge, String orderId, List<Load> loads, List<AgvError> errors,
                     Integer remainingNodes, Integer remainingEdges, boolean commLost, long lastHeaderId,
                     Instant lastTs, Instant lastReceivedAt) {
        this(agvId, x, y, theta, lastNodeId, driving, batteryCharge, orderId, loads, errors, remainingNodes,
                remainingEdges, commLost, lastHeaderId, lastTs, lastReceivedAt, null);
    }

    public AgvStatus withCommLost() {
        return new AgvStatus(agvId, x, y, theta, lastNodeId, driving, batteryCharge, orderId, loads, errors,
                remainingNodes, remainingEdges, true, lastHeaderId, lastTs, lastReceivedAt, nextNodeId);
    }
}
