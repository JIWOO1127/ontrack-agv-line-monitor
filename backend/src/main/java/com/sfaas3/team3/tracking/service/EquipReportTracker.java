package com.sfaas3.team3.tracking.service;

import com.sfaas3.team3.tracking.domain.EquipEventEntry;
import com.sfaas3.team3.tracking.domain.EquipValues;
import com.sfaas3.team3.tracking.dto.EquipDataMessage;
import com.sfaas3.team3.tracking.dto.EquipEventMessage;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * 설비가 보낸 이벤트(event)와 값(data)을 관리한다 (T3-47).
 * 설비 상태(status)는 EquipmentTracker가 맡는다. 여기서는 상태를 바꾸지 않는다(11/17 결정).
 */
class EquipReportTracker {

    /** 설비별로 메모리에 두는 최근 이벤트 수 (상태 변화 이력과 같은 20개, 계약 4장) */
    static final int RECENT_EVENTS = 20;
    static final String RECOVER = "RECOVER";

    private final CurrentStateStore store;

    EquipReportTracker(CurrentStateStore store) {
        this.store = store;
    }

    /** 이벤트를 기록하고 그 기록을 돌려준다(저장용). RECOVER의 alarm_code는 계약상 null이라 와도 버린다 */
    EquipEventEntry applyEvent(EquipEventMessage m, Instant ts, Instant receivedAt) {
        String alarmCode = RECOVER.equals(m.eventType()) ? null : m.alarmCode();
        EquipEventEntry entry = new EquipEventEntry(m.msgId(), m.equipId(), m.eventType(), m.bodyNo(), m.result(),
                m.ngCode(), alarmCode, m.kitCode(), m.qty(), m.stock(), ts, receivedAt);
        record(entry);
        return entry;
    }

    /** 마지막 값을 통째로 바꾼다. 이전 키는 남기지 않는다 */
    void applyData(EquipDataMessage m, Instant ts, Instant receivedAt) {
        store.putEquipValues(new EquipValues(m.equipId(), m.values(), ts, receivedAt));
    }

    /** 재시작 복구. DB에서 읽은 설비별 최근 이벤트를 넣는다. values는 DB에 없으므로 다음 data를 기다린다 */
    void restore(List<EquipEventEntry> events) {
        events.forEach(this::record);
    }

    List<EquipEventEntry> events(String equipId) {
        return store.getEquipEvents(equipId);
    }

    Optional<EquipValues> values(String equipId) {
        return store.getEquipValues(equipId);
    }

    /**
     * ts 순서로 끼워 넣고 최근 RECENT_EVENTS개만 남긴다. 늦게 도착한 이벤트도 제자리에 놓는다(계약 3.3 "ts로 시간순 정렬").
     * 정렬은 안정 정렬이라 ts가 같으면 받은 순서를 지킨다. 리스트는 새로 만들어 통째로 바꾼다(읽는 쪽 보호).
     */
    private void record(EquipEventEntry entry) {
        List<EquipEventEntry> next = new ArrayList<>(events(entry.equipId()));
        next.add(entry);
        next.sort(Comparator.comparing(EquipEventEntry::ts));
        while (next.size() > RECENT_EVENTS) {
            next.removeFirst(); // 가장 오래된 것
        }
        store.putEquipEvents(entry.equipId(), next);
    }
}
