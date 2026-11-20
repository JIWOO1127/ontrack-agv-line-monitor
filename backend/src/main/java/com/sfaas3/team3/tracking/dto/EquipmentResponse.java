package com.sfaas3.team3.tracking.dto;

import com.sfaas3.team3.tracking.domain.EquipEventEntry;
import com.sfaas3.team3.tracking.domain.EquipValues;
import com.sfaas3.team3.tracking.domain.EquipmentEvent;
import com.sfaas3.team3.tracking.domain.EquipmentState;
import com.sfaas3.team3.tracking.domain.StateDurations;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * 설비 1대. 목록 항목 = 상세 = /topic/equipments 메시지 (docs/api/tracking.md).
 *
 * @param state       RUN, IDLE, STOP, FAULT, COMM_LOST. 메시지를 받은 적 없으면 null
 * @param utilization 가동률 0~1. 모르면 null
 * @param values      마지막 data의 values 그대로. 받은 적 없으면 null (T3-47)
 * @param valuesTs    그 data의 ts. values가 null이면 null
 * @param recentEquipEvents 설비가 보낸 이벤트, ts 순서로 최근 20개. recentEvents(상태 변화)와 다르다
 * @param commMonitored 자체 status 통신 감시 여부. false이면 현재 상태·수신 시각은 null이며 과거 이력은 보존한다
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record EquipmentResponse(
        String equipId,
        String state,
        String currentBodyNo,
        String alarmCode,
        OffsetDateTime stateSince,
        OffsetDateTime lastTs,
        OffsetDateTime lastReceivedAt,
        Double utilization,
        List<EquipmentEventResponse> recentEvents,
        Map<String, Object> values,
        OffsetDateTime valuesTs,
        List<EquipEventEntryResponse> recentEquipEvents,
        boolean commMonitored) {

    /**
     * @param values 마지막 설비 값. 없으면 null
     */
    public static EquipmentResponse from(EquipmentState s, List<EquipmentEvent> history, StateDurations durations,
                                         EquipValues values, List<EquipEventEntry> equipEvents) {
        Double utilization = durations == null || durations.utilization().isEmpty()
                ? null : durations.utilization().getAsDouble();
        return new EquipmentResponse(s.equipId(), s.state().name(), s.currentBodyNo(), s.alarmCode(),
                KstTime.of(s.stateSince()), KstTime.of(s.lastTs()), KstTime.of(s.lastReceivedAt()), utilization,
                history.stream().map(EquipmentEventResponse::from).toList(),
                values == null ? null : values.values(), values == null ? null : KstTime.of(values.ts()),
                equipEvents.stream().map(EquipEventEntryResponse::from).toList(), true);
    }

    /**
     * 상태 메시지(status)를 받은 적 없는 설비. 기준정보에 있으면 목록에 나온다(3D 화면이 기준정보 전체를 그린다).
     * data·이벤트만 먼저 받았으면 그것은 싣는다 (T3-47).
     */
    public static EquipmentResponse unknown(String equipId, EquipValues values, List<EquipEventEntry> equipEvents) {
        return new EquipmentResponse(equipId, null, null, null, null, null, null, null, List.of(),
                values == null ? null : values.values(), values == null ? null : KstTime.of(values.ts()),
                equipEvents.stream().map(EquipEventEntryResponse::from).toList(), true);
    }

    /** 자체 status를 보내지 않는 설비. 과거 이력은 보존하고 현재 통신 상태로 해석하지 않는다. */
    public static EquipmentResponse notMonitored(String equipId, List<EquipmentEvent> history,
                                                  EquipValues values, List<EquipEventEntry> equipEvents) {
        return new EquipmentResponse(equipId, null, null, null, null, null, null, null,
                history.stream().map(EquipmentEventResponse::from).toList(),
                values == null ? null : values.values(), values == null ? null : KstTime.of(values.ts()),
                equipEvents.stream().map(EquipEventEntryResponse::from).toList(), false);
    }
}
