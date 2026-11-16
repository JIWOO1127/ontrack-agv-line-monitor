package com.sfaas3.team3.tracking.service;

import com.sfaas3.team3.tracking.domain.LineCondition;
import com.sfaas3.team3.tracking.domain.LineState;
import com.sfaas3.team3.tracking.dto.LineStatusMessage;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 라인·BF 구역의 현재 상태. 상태는 "지금 어떤가"라서 받을 때마다 덮어쓴다.
 */
class LineTracker {

    // 화면·REST가 다른 스레드에서 읽으므로 ConcurrentHashMap (AGENTS.md §5)
    private final Map<String, LineState> lines = new ConcurrentHashMap<>();

    void apply(LineStatusMessage m, Instant ts, Instant receivedAt) {
        LineCondition state = LineCondition.valueOf(m.state()); // 검사를 통과했으므로 3개 값 중 하나
        lines.put(m.zoneId(), new LineState(
                m.zoneId(), state, m.occupied(), m.capacity(), m.stopReason(), ts, receivedAt));
    }

    /**
     * silentSince 이후로 한 번도 받지 못한 구역을 COMM_LOST로 바꾼다.
     * 메인 라인은 가볍게 두기로 해서(11/16) 라인 상태 이력은 남기지 않는다.
     */
    List<LineState> checkCommLost(Instant silentSince) {
        List<LineState> changed = new ArrayList<>();
        for (LineState current : lines.values()) {
            if (current.state() != LineCondition.COMM_LOST && !current.lastReceivedAt().isAfter(silentSince)) {
                LineState lost = current.commLost();
                lines.put(current.zoneId(), lost);
                changed.add(lost);
            }
        }
        return changed;
    }

    /** 재시작 복구. 마지막 수신 시각은 복구한 시각으로 둔다 (EquipmentTracker.restore 참고) */
    void restore(List<LineState> states, Instant restoredAt) {
        for (LineState s : states) {
            lines.put(s.zoneId(), new LineState(s.zoneId(), s.state(), s.occupied(), s.capacity(), s.stopReason(),
                    s.lastTs(), restoredAt));
        }
    }

    Optional<LineState> find(String zoneId) {
        return Optional.ofNullable(lines.get(zoneId));
    }
}
