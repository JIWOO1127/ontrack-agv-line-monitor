package com.sfaas3.team3.tracking.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.util.List;

/**
 * VDA 5050 2.1.0 `uagv/v2/ontrack/{agv_id}/state` (인터페이스 계약 3.9). 받은 그대로 담는다(검사 전).
 * VDA 5050 표준이라 필드 이름이 camelCase이고, msg_id·ts 대신 headerId·timestamp(UTC)가 있다.
 * 머리 필드와 OnTrack이 쓰는 필드만 담고 나머지(nodeStates, velocity, safetyState 등)는 무시한다 (decision D-023).
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record AgvStateMessage(
        // 머리 필드
        Long headerId,
        String timestamp,
        String version,
        String manufacturer,
        String serialNumber,
        // OnTrack이 쓰는 필드 (계약 3.9)
        String orderId,
        String lastNodeId,
        Boolean driving,
        AgvPosition agvPosition,
        BatteryState batteryState,
        List<Load> loads,
        List<AgvError> errors) implements IncomingMessage {

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record AgvPosition(Double x, Double y, Double theta, String mapId, Boolean positionInitialized) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record BatteryState(Double batteryCharge, Boolean charging) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Load(String loadId, String loadType) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record AgvError(String errorType, String errorLevel, String errorDescription) {
    }
}
