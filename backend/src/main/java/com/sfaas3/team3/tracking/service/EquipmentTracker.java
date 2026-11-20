package com.sfaas3.team3.tracking.service;

import com.sfaas3.team3.tracking.domain.EquipState;
import com.sfaas3.team3.tracking.domain.EquipmentEvent;
import com.sfaas3.team3.tracking.domain.EquipmentState;
import com.sfaas3.team3.tracking.domain.StateDurations;
import com.sfaas3.team3.tracking.dto.EquipStatusMessage;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * 설비 현재 상태, 상태 변화 이력, 통신 끊김을 관리한다.
 */
class EquipmentTracker {

    /** 메모리에 두는 설비별 최근 이력 수 (인터페이스 계약 4장 "최근 이벤트 20개"). 전체는 3단계에서 DB에 */
    static final int RECENT_EVENTS = 20;

    // 상태와 이력은 저장소에 둔다. 지금은 메모리, 여러 대로 늘리면 Redis (decision D-049)
    private final CurrentStateStore store;

    EquipmentTracker(CurrentStateStore store) {
        this.store = store;
    }

    /** @return 상태가 바뀌었으면 그 이력, 같은 상태면 null (저장할 이력이 있는지 알려 준다) */
    EquipmentEvent apply(EquipStatusMessage m, Instant ts, Instant receivedAt) {
        EquipState state = EquipState.valueOf(m.state()); // 검사를 통과했으므로 4개 값 중 하나
        EquipmentState previous = store.getEquipment(m.equipId()).orElse(null);
        EquipmentState next = previous == null
                ? EquipmentState.first(m.equipId(), state, m.currentBodyNo(), m.alarmCode(), ts, receivedAt)
                : previous.received(state, m.currentBodyNo(), m.alarmCode(), ts, receivedAt);
        store.putEquipment(next);

        EquipState from = previous == null ? null : previous.state();
        if (from == state) { // 상태가 바뀔 때만 이력 (D-011)
            return null;
        }
        EquipmentEvent event = new EquipmentEvent(m.equipId(), from, state, ts, m.alarmCode());
        record(event);
        return event;
    }

    /**
     * silentSince 이후로 한 번도 받지 못한 설비를 COMM_LOST로 바꾼다.
     *
     * @return 이번에 끊김으로 바뀐 설비들의 이력
     */
    List<EquipmentEvent> checkCommLost(Instant silentSince, Instant now, Set<String> excludedEquipIds) {
        List<EquipmentEvent> changed = new ArrayList<>();
        for (EquipmentState current : store.allEquipments()) { // 마지막 수신 시각도 저장소 값
            if (excludedEquipIds.contains(current.equipId())) continue;
            if (current.state() != EquipState.COMM_LOST && !current.lastReceivedAt().isAfter(silentSince)) {
                store.putEquipment(current.commLost(now));
                EquipmentEvent event =
                        new EquipmentEvent(current.equipId(), current.state(), EquipState.COMM_LOST, now, null);
                record(event);
                changed.add(event);
            }
        }
        return changed;
    }

    /**
     * 재시작 복구. DB의 마지막 상태와 최근 이력을 그대로 넣는다.
     * 마지막 수신 시각은 복구한 시각으로 둔다: 꺼져 있던 동안은 못 받은 것이 당연하므로,
     * 복구 후 판정 시간 안에 다시 오지 않을 때만 끊김으로 본다 (decision D-043).
     */
    void restore(List<EquipmentState> states, List<EquipmentEvent> events, Instant restoredAt) {
        for (EquipmentState s : states) {
            store.putEquipment(new EquipmentState(s.equipId(), s.state(), s.currentBodyNo(),
                    s.alarmCode(), s.lastTs(), restoredAt, s.stateSince(), s.closed()));
        }
        events.forEach(this::record);
    }

    Optional<EquipmentState> find(String equipId) {
        return store.getEquipment(equipId);
    }

    Optional<StateDurations> durations(String equipId, Instant now) {
        return find(equipId).map(state -> state.durationsAt(now));
    }

    List<EquipmentEvent> history(String equipId) {
        return store.getEquipmentHistory(equipId);
    }

    /** 최근 RECENT_EVENTS개만 남긴다. 리스트는 새로 만들어 통째로 바꾼다(읽는 쪽 보호). */
    private void record(EquipmentEvent event) {
        List<EquipmentEvent> next = new ArrayList<>(history(event.equipId()));
        next.add(event);
        if (next.size() > RECENT_EVENTS) {
            next.remove(0);
        }
        store.putEquipmentHistory(event.equipId(), next);
    }
}
