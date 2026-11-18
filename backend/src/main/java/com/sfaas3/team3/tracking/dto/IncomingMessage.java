package com.sfaas3.team3.tracking.dto;

/**
 * M8이 받는 메시지 종류. sealed라서 switch에서 빠진 종류가 있으면 컴파일 오류가 난다.
 */
public sealed interface IncomingMessage
        permits AgvStateMessage, EquipDataMessage, EquipEventMessage, EquipStatusMessage, FmsAssignmentMessage, FmsTaskMessage, LineStatusMessage,
        VehicleEventMessage {
}
