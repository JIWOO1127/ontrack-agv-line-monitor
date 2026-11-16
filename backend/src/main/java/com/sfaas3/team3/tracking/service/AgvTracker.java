package com.sfaas3.team3.tracking.service;

import com.sfaas3.team3.tracking.domain.AgvStatus;
import com.sfaas3.team3.tracking.dto.AgvStateMessage.AgvPosition;
import com.sfaas3.team3.tracking.dto.AgvStateMessage;
import java.time.Instant;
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
    void checkCommLost(Instant silentSince) {
        agvs.replaceAll((id, current) ->
                !current.commLost() && !current.lastReceivedAt().isAfter(silentSince)
                        ? current.withCommLost()
                        : current);
    }

    Optional<AgvStatus> find(String agvId) {
        return Optional.ofNullable(agvs.get(agvId));
    }
}
