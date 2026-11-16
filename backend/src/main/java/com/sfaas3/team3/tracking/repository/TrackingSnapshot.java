package com.sfaas3.team3.tracking.repository;

import com.sfaas3.team3.tracking.domain.AgvStatus;
import com.sfaas3.team3.tracking.domain.EquipmentEvent;
import com.sfaas3.team3.tracking.domain.EquipmentState;
import com.sfaas3.team3.tracking.domain.LineState;
import com.sfaas3.team3.tracking.domain.WorkOrderEvent;
import java.util.List;

/**
 * 재시작 복구에 쓰는 DB의 마지막 상태 (decision D-043).
 *
 * @param equipmentEvents 설비별 최근 이력. 설비 ID 순, 그 안에서 오래된 것부터
 * @param vehicleEvents   받은 차량 이벤트 전부. 받은 순서(id)대로
 */
public record TrackingSnapshot(
        List<EquipmentState> equipments,
        List<EquipmentEvent> equipmentEvents,
        List<LineState> lines,
        List<AgvStatus> agvs,
        List<WorkOrderEvent> vehicleEvents) {

    public static TrackingSnapshot empty() {
        return new TrackingSnapshot(List.of(), List.of(), List.of(), List.of(), List.of());
    }
}
