package com.sfaas3.team3.tracking.service;

import com.sfaas3.team3.tracking.domain.EquipState;
import com.sfaas3.team3.tracking.domain.EquipmentEvent;
import com.sfaas3.team3.tracking.domain.EquipmentState;
import com.sfaas3.team3.tracking.domain.StateDurations;
import com.sfaas3.team3.tracking.dto.EquipStatusMessage;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 설비 현재 상태, 상태 변화 이력, 통신 끊김을 관리한다.
 */
class EquipmentTracker {

    /** 메모리에 두는 설비별 최근 이력 수 (인터페이스 계약 4장 "최근 이벤트 20개"). 전체는 3단계에서 DB에 */
    static final int RECENT_EVENTS = 20;

    // 화면·REST가 다른 스레드에서 읽으므로 ConcurrentHashMap (AGENTS.md §5)
    private final Map<String, EquipmentState> equipments = new ConcurrentHashMap<>();
    private final Map<String, List<EquipmentEvent>> recentEvents = new ConcurrentHashMap<>();

    void apply(EquipStatusMessage m, Instant ts, Instant receivedAt) {
        EquipState state = EquipState.valueOf(m.state()); // 검사를 통과했으므로 4개 값 중 하나
        EquipmentState previous = equipments.get(m.equipId());
        EquipmentState next = previous == null
                ? EquipmentState.first(m.equipId(), state, m.currentBodyNo(), m.alarmCode(), ts, receivedAt)
                : previous.received(state, m.currentBodyNo(), m.alarmCode(), ts, receivedAt);
        equipments.put(m.equipId(), next);

        EquipState from = previous == null ? null : previous.state();
        if (from != state) { // 상태가 바뀔 때만 이력 (D-011)
            record(new EquipmentEvent(m.equipId(), from, state, ts, m.alarmCode()));
        }
    }

    /** silentSince 이후로 한 번도 받지 못한 설비를 COMM_LOST로 바꾼다. */
    void checkCommLost(Instant silentSince, Instant now) {
        for (EquipmentState current : equipments.values()) {
            if (current.state() != EquipState.COMM_LOST && !current.lastReceivedAt().isAfter(silentSince)) {
                equipments.put(current.equipId(), current.commLost(now));
                record(new EquipmentEvent(current.equipId(), current.state(), EquipState.COMM_LOST, now, null));
            }
        }
    }

    Optional<EquipmentState> find(String equipId) {
        return Optional.ofNullable(equipments.get(equipId));
    }

    Optional<StateDurations> durations(String equipId, Instant now) {
        return find(equipId).map(state -> state.durationsAt(now));
    }

    List<EquipmentEvent> history(String equipId) {
        return recentEvents.getOrDefault(equipId, List.of());
    }

    /** 최근 RECENT_EVENTS개만 남긴다. 리스트는 새로 만들어 통째로 바꾼다(읽는 쪽 보호). */
    private void record(EquipmentEvent event) {
        List<EquipmentEvent> next = new ArrayList<>(history(event.equipId()));
        next.add(event);
        if (next.size() > RECENT_EVENTS) {
            next.remove(0);
        }
        recentEvents.put(event.equipId(), List.copyOf(next));
    }
}
