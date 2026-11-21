package com.sfaas3.team3.tracking.service;

import com.sfaas3.team3.tracking.domain.AgvStatus;
import com.sfaas3.team3.tracking.dto.AgvStateMessage.AgvPosition;
import com.sfaas3.team3.tracking.dto.AgvStateMessage;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * AGV 현재 상태와 통신 끊김을 관리한다.
 */
class AgvTracker {

    // 상태는 저장소에 둔다. 지금은 메모리, 여러 대로 늘리면 Redis (decision D-049)
    private final CurrentStateStore store;

    AgvTracker(CurrentStateStore store) {
        this.store = store;
    }

    void apply(AgvStateMessage m, Instant ts, Instant receivedAt) {
        AgvPosition p = m.agvPosition(); // VDA 5050에서 위치는 선택 필드
        store.putAgv(new AgvStatus(
                m.serialNumber(),
                p == null ? null : p.x(),
                p == null ? null : p.y(),
                p == null ? null : p.theta(),
                m.lastNodeId(),
                m.driving(),
                m.batteryState().batteryCharge(),
                m.orderId(),
                m.loads() == null ? List.of() : m.loads(),
                m.errors() == null ? List.of() : m.errors(),
                m.nodeStates() == null ? null : m.nodeStates().size(), // 없으면 모름 (D-064)
                m.edgeStates() == null ? null : m.edgeStates().size(),
                false, // 받았으므로 통신 정상
                m.headerId(),
                ts,
                receivedAt,
                nextNode(m.nodeStates()))); // T3-98: 복귀 중 AGV 의 BF까지 시간. DB에는 저장하지 않는다
    }

    /** 다음에 닿을 주문 노드. VDA 5050 nodeStates 는 아직 안 지난 노드라 sequenceId 가 가장 작은 것. 없으면 null */
    static String nextNode(List<AgvStateMessage.NodeState> nodes) {
        if (nodes == null || nodes.isEmpty()) {
            return null;
        }
        return nodes.stream()
                .min(java.util.Comparator.comparingLong(n -> n.sequenceId() == null ? Long.MAX_VALUE : n.sequenceId()))
                .map(AgvStateMessage.NodeState::nodeId)
                .orElse(null);
    }

    /** silentSince 이후로 한 번도 받지 못한 AGV를 통신 끊김으로 바꾼다. */
    List<AgvStatus> checkCommLost(Instant silentSince) {
        List<AgvStatus> changed = new ArrayList<>();
        for (AgvStatus current : store.allAgvs()) { // 마지막 수신 시각도 저장소 값
            if (!current.commLost() && !current.lastReceivedAt().isAfter(silentSince)) {
                AgvStatus lost = current.withCommLost();
                store.putAgv(lost);
                changed.add(lost);
            }
        }
        return changed;
    }

    /** 재시작 복구. 마지막 수신 시각은 복구한 시각으로 둔다 (EquipmentTracker.restore 참고) */
    void restore(List<AgvStatus> states, Instant restoredAt) {
        for (AgvStatus s : states) {
            store.putAgv(new AgvStatus(s.agvId(), s.x(), s.y(), s.theta(), s.lastNodeId(), s.driving(),
                    s.batteryCharge(), s.orderId(), s.loads(), s.errors(), s.remainingNodes(), s.remainingEdges(),
                    s.commLost(), s.lastHeaderId(),
                    s.lastTs(), restoredAt));
        }
    }

    Optional<AgvStatus> find(String agvId) {
        return store.getAgv(agvId);
    }
}
