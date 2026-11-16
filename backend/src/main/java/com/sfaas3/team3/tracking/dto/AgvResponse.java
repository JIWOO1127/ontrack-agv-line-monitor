package com.sfaas3.team3.tracking.dto;

import com.sfaas3.team3.tracking.domain.AgvStatus;
import java.time.OffsetDateTime;
import java.util.List;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * AGV 1대. 목록 항목 = 상세 = /topic/agvs 메시지 (docs/api/tracking.md).
 *
 * @param orderId  지금 운반 작업. FMS가 task_id와 같게 둔다(계약 3.9)
 * @param commLost state가 5초 동안 안 옴. 메시지를 받은 적 없으면 null
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record AgvResponse(
        String agvId,
        Double x,
        Double y,
        Double theta,
        String lastNodeId,
        Boolean driving,
        Double batteryCharge,
        String orderId,
        List<LoadResponse> loads,
        List<AgvErrorResponse> errors,
        Integer remainingNodes, // 남은 주문 노드 수(nodeStates 개수). null이면 모름 (D-064)
        Integer remainingEdges,
        Boolean commLost,
        OffsetDateTime lastTs,
        OffsetDateTime lastReceivedAt) {

    /** @param loadType BODY 차체, KIT 키트 */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record LoadResponse(String loadId, String loadType) {
    }

    /** VDA 5050 오류 한 건 */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record AgvErrorResponse(String errorType, String errorLevel, String errorDescription) {
    }

    public static AgvResponse from(AgvStatus s) {
        return new AgvResponse(s.agvId(), s.x(), s.y(), s.theta(), s.lastNodeId(), s.driving(), s.batteryCharge(),
                s.orderId(),
                s.loads().stream().map(l -> new LoadResponse(l.loadId(), l.loadType())).toList(),
                s.errors().stream()
                        .map(e -> new AgvErrorResponse(e.errorType(), e.errorLevel(), e.errorDescription()))
                        .toList(),
                s.remainingNodes(), s.remainingEdges(),
                s.commLost(), KstTime.of(s.lastTs()), KstTime.of(s.lastReceivedAt()));
    }

    /** 기준정보에는 있지만 state를 받은 적 없는 AGV */
    public static AgvResponse unknown(String agvId) {
        return new AgvResponse(agvId, null, null, null, null, null, null, null, List.of(), List.of(),
                null, null, null, null, null);
    }
}
