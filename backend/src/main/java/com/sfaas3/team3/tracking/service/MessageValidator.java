package com.sfaas3.team3.tracking.service;

import com.sfaas3.team3.tracking.domain.MasterData;
import com.sfaas3.team3.tracking.dto.AgvStateMessage;
import com.sfaas3.team3.tracking.dto.EquipStatusMessage;
import com.sfaas3.team3.tracking.dto.FmsAssignmentMessage;
import com.sfaas3.team3.tracking.dto.FmsTaskMessage;
import com.sfaas3.team3.tracking.dto.IncomingMessage;
import com.sfaas3.team3.tracking.dto.LineStatusMessage;
import com.sfaas3.team3.tracking.dto.RejectReason;
import com.sfaas3.team3.tracking.dto.RejectedMessageException;
import com.sfaas3.team3.tracking.dto.VehicleEventMessage;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.Collection;
import java.util.Set;

/**
 * 받은 메시지를 검사한다: 필수 필드 → 기준정보 ID → 코드 값·범위 → 시각 형식.
 * 통과하지 못하면 RejectedMessageException을 던진다.
 */
class MessageValidator {

    private static final Set<String> EQUIP_STATES = Set.of("RUN", "IDLE", "STOP", "FAULT");
    private static final Set<String> LINE_STATES = Set.of("RUN", "STOP", "BLOCKED");
    private static final Set<String> PHASES = Set.of("ARRIVE", "START", "END");
    private static final Set<String> RESULTS = Set.of("OK", "NG");
    /** FMS task 종류 (계약 3.7) */
    static final Set<String> TASK_TYPES = Set.of("BODY_TRANSFER", "KIT_SUPPLY", "CHARGE");
    /**
     * 공통 코드 "운송 작업 상태"(REQUESTED~CANCELLED) + 계약 3.7의 PLANNED.
     * 시트는 REQUESTED, 계약·FMS는 PLANNED라 둘 다 받는다(어느 쪽으로 맞출지 확인 필요, decision D-066).
     */
    public static final Set<String> TASK_STATUSES = Set.of("PLANNED", "REQUESTED", "ASSIGNED", "TO_PICKUP",
            "LOADING", "TO_DROPOFF", "UNLOADING", "COMPLETED", "BLOCKED", "FAILED", "CANCELLED");
    /** 배정 이유 (계약 3.8) */
    private static final Set<String> ASSIGNMENT_REASONS =
            Set.of("NEAREST", "REASSIGN_CELL_FAULT", "REASSIGN_AGV_LOST", "MANUAL");
    /** VDA 5050 batteryCharge는 0~100 % */
    private static final double MAX_BATTERY = 100.0;
    /** 점유 칸 수를 꼭 보내야 하는 구역 (인터페이스 계약 3.4) */
    private static final String BUFFER_ZONE = "BF";

    private final MasterData masterData;

    MessageValidator(MasterData masterData) {
        this.masterData = masterData;
    }

    /** 검사하고, 통과하면 메시지의 이벤트 시각(ts)을 돌려준다. */
    Instant validate(IncomingMessage message) {
        return switch (message) {
            case EquipStatusMessage m -> {
                require("msg_id", m.msgId());
                require("ts", m.ts());
                require("equip_id", m.equipId());
                require("state", m.state());
                known("equip_id", m.equipId(), masterData.equipIds());
                oneOf("state", m.state(), EQUIP_STATES);
                yield parseTs(m.ts());
            }
            case LineStatusMessage m -> {
                require("msg_id", m.msgId());
                require("ts", m.ts());
                require("zone_id", m.zoneId());
                require("state", m.state());
                if (BUFFER_ZONE.equals(m.zoneId())) {
                    require("occupied", m.occupied());
                    require("capacity", m.capacity());
                }
                known("zone_id", m.zoneId(), masterData.zoneIds());
                oneOf("state", m.state(), LINE_STATES);
                checkOccupancy(m.occupied(), m.capacity());
                yield parseTs(m.ts());
            }
            case VehicleEventMessage m -> {
                require("msg_id", m.msgId());
                require("ts", m.ts());
                require("event_type", m.eventType());
                require("body_no", m.bodyNo());
                switch (m.eventType()) {
                    case "BODY_REGISTERED" -> {
                        require("spec", m.spec());
                        known("spec", m.spec(), masterData.specCodes());
                    }
                    case "STEP" -> {
                        require("step_id", m.stepId());
                        require("phase", m.phase());
                        if (!masterData.hasStep(m.stepId())) {
                            throw reject(RejectReason.UNKNOWN_ID, "step_id=" + m.stepId());
                        }
                        oneOf("phase", m.phase(), PHASES);
                        if (m.result() != null) {
                            oneOf("result", m.result(), RESULTS);
                        }
                    }
                    default -> throw reject(RejectReason.INVALID_VALUE, "event_type=" + m.eventType());
                }
                yield parseTs(m.ts());
            }
            case AgvStateMessage m -> {
                require("headerId", m.headerId());
                require("timestamp", m.timestamp());
                require("serialNumber", m.serialNumber());
                require("driving", m.driving());
                require("batteryState", m.batteryState());
                require("batteryState.batteryCharge", m.batteryState().batteryCharge());
                known("serialNumber", m.serialNumber(), masterData.agvIds());
                double charge = m.batteryState().batteryCharge();
                if (charge < 0 || charge > MAX_BATTERY) {
                    throw reject(RejectReason.INVALID_VALUE, "batteryCharge=" + charge);
                }
                yield parseTs(m.timestamp()); // UTC "Z"도 OffsetDateTime으로 읽힌다
            }
            case FmsTaskMessage m -> {
                require("msg_id", m.msgId());
                require("ts", m.ts());
                require("task_id", m.taskId());
                require("type", m.type());
                require("status", m.status());
                require("revision", m.revision()); // 순서 판단에 꼭 필요하다 (계약 3.7, T3-26)
                if (m.agvId() != null) {           // 배정 전 task는 AGV가 없다
                    known("agv_id", m.agvId(), masterData.agvIds());
                }
                oneOf("type", m.type(), TASK_TYPES);
                oneOf("status", m.status(), TASK_STATUSES);
                atLeast("revision", m.revision(), 1);
                atLeast("eta_s", m.etaS(), 0);
                atLeast("plan_seq", m.planSeq(), 1);
                atLeast("leg", m.leg(), 1);
                yield parseTs(m.ts());
            }
            case FmsAssignmentMessage m -> {
                require("msg_id", m.msgId());
                require("ts", m.ts());
                require("task_id", m.taskId());
                require("agv_id", m.agvId());
                require("reason", m.reason());
                known("agv_id", m.agvId(), masterData.agvIds());
                oneOf("reason", m.reason(), ASSIGNMENT_REASONS);
                yield parseTs(m.ts());
            }
        };
    }

    /** value가 있으면 min 이상이어야 한다. 없으면(null) 검사하지 않는다 */
    private static void atLeast(String field, Number value, long min) {
        if (value != null && value.longValue() < min) {
            throw reject(RejectReason.INVALID_VALUE, field + "=" + value);
        }
    }

    private static void require(String field, Object value) {
        if (value == null) {
            throw reject(RejectReason.MISSING_FIELD, field);
        }
    }

    private static void known(String field, String value, Collection<String> ids) {
        if (!ids.contains(value)) {
            throw reject(RejectReason.UNKNOWN_ID, field + "=" + value);
        }
    }

    private static void oneOf(String field, String value, Set<String> allowed) {
        if (!allowed.contains(value)) {
            throw reject(RejectReason.INVALID_VALUE, field + "=" + value);
        }
    }

    /** 0 ≤ 점유 칸 수 ≤ 칸 수 */
    private static void checkOccupancy(Integer occupied, Integer capacity) {
        if (occupied != null && occupied < 0) {
            throw reject(RejectReason.INVALID_VALUE, "occupied=" + occupied);
        }
        if (capacity != null && capacity < 0) {
            throw reject(RejectReason.INVALID_VALUE, "capacity=" + capacity);
        }
        if (occupied != null && capacity != null && occupied > capacity) {
            throw reject(RejectReason.INVALID_VALUE, "occupied=" + occupied + " > capacity=" + capacity);
        }
    }

    /** ISO 8601, 시간대 포함 (인터페이스 계약 1장). 시간대가 없으면 형식 오류로 본다. */
    private static Instant parseTs(String ts) {
        try {
            return OffsetDateTime.parse(ts).toInstant();
        } catch (DateTimeParseException e) {
            throw reject(RejectReason.INVALID_VALUE, "ts=" + ts);
        }
    }

    private static RejectedMessageException reject(RejectReason reason, String detail) {
        return new RejectedMessageException(reason, detail);
    }
}
