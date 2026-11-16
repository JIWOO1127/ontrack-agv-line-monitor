package com.sfaas3.team3.tracking.dto;

import com.sfaas3.team3.tracking.domain.EquipmentEvent;
import com.sfaas3.team3.tracking.domain.EquipmentState;
import com.sfaas3.team3.tracking.domain.StateDurations;
import java.time.OffsetDateTime;
import java.util.List;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * 설비 1대. 목록 항목 = 상세 = /topic/equipments 메시지 (docs/api/tracking.md).
 *
 * @param state       RUN, IDLE, STOP, FAULT, COMM_LOST. 메시지를 받은 적 없으면 null
 * @param utilization 가동률 0~1. 모르면 null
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
        List<EquipmentEventResponse> recentEvents) {

    public static EquipmentResponse from(EquipmentState s, List<EquipmentEvent> history, StateDurations durations) {
        Double utilization = durations == null || durations.utilization().isEmpty()
                ? null : durations.utilization().getAsDouble();
        return new EquipmentResponse(s.equipId(), s.state().name(), s.currentBodyNo(), s.alarmCode(),
                KstTime.of(s.stateSince()), KstTime.of(s.lastTs()), KstTime.of(s.lastReceivedAt()), utilization,
                history.stream().map(EquipmentEventResponse::from).toList());
    }

    /** 기준정보에는 있지만 메시지를 받은 적 없는 설비 (3D 화면이 기준정보 전체를 그린다) */
    public static EquipmentResponse unknown(String equipId) {
        return new EquipmentResponse(equipId, null, null, null, null, null, null, null, List.of());
    }
}
