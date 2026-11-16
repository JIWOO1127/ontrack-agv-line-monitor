package com.sfaas3.team3.tracking.service;

import com.sfaas3.team3.tracking.domain.AgvStatus;
import com.sfaas3.team3.tracking.dto.AgvStateMessage.AgvPosition;
import com.sfaas3.team3.tracking.dto.AgvStateMessage;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * AGV 현재 상태와 통신 끊김을 관리한다.
 */
class AgvTracker {

    // 화면·REST가 다른 스레드에서 읽으므로 ConcurrentHashMap (AGENTS.md §5)
    private final Map<String, AgvStatus> agvs = new ConcurrentHashMap<>();

    void apply(AgvStateMessage m, Instant ts, Instant receivedAt) {
        AgvPosition p = m.agvPosition(); // VDA 5050에서 위치는 선택 필드
        agvs.put(m.serialNumber(), new AgvStatus(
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
                false, // 받았으므로 통신 정상
                m.headerId(),
                ts,
                receivedAt));
    }

    /** silentSince 이후로 한 번도 받지 못한 AGV를 통신 끊김으로 바꾼다. */
    List<AgvStatus> checkCommLost(Instant silentSince) {
        List<AgvStatus> changed = new ArrayList<>();
        for (AgvStatus current : agvs.values()) {
            if (!current.commLost() && !current.lastReceivedAt().isAfter(silentSince)) {
                AgvStatus lost = current.withCommLost();
                agvs.put(current.agvId(), lost);
                changed.add(lost);
            }
        }
        return changed;
    }

    /** 재시작 복구. 마지막 수신 시각은 복구한 시각으로 둔다 (EquipmentTracker.restore 참고) */
    void restore(List<AgvStatus> states, Instant restoredAt) {
        for (AgvStatus s : states) {
            agvs.put(s.agvId(), new AgvStatus(s.agvId(), s.x(), s.y(), s.theta(), s.lastNodeId(), s.driving(),
                    s.batteryCharge(), s.orderId(), s.loads(), s.errors(), s.commLost(), s.lastHeaderId(),
                    s.lastTs(), restoredAt));
        }
    }

    Optional<AgvStatus> find(String agvId) {
        return Optional.ofNullable(agvs.get(agvId));
    }
}
