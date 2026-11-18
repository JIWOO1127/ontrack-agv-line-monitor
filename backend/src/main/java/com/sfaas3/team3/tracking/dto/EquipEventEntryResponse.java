package com.sfaas3.team3.tracking.dto;

import com.sfaas3.team3.tracking.domain.EquipEventEntry;
import java.time.OffsetDateTime;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * 설비가 보낸 이벤트 한 건 (설비 응답의 recent_equip_events 항목, docs/api/tracking.md, T3-47).
 * 모든 항목이 같은 필드를 갖고, 그 event_type에 없는 필드는 null이다.
 *
 * @param at 이벤트 메시지의 ts (+09:00)
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record EquipEventEntryResponse(
        String eventType,
        OffsetDateTime at,
        String bodyNo,
        String result,
        String ngCode,
        String alarmCode,
        String kitCode,
        Integer qty,
        Integer stock) {

    static EquipEventEntryResponse from(EquipEventEntry e) {
        return new EquipEventEntryResponse(e.eventType(), KstTime.of(e.ts()), e.bodyNo(), e.result(), e.ngCode(),
                e.alarmCode(), e.kitCode(), e.qty(), e.stock());
    }
}
