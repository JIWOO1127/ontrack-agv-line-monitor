package com.sfaas3.team3.tracking.service;

import com.sfaas3.team3.tracking.domain.MasterData;
import com.sfaas3.team3.tracking.dto.AgvStateMessage;
import com.sfaas3.team3.tracking.dto.EquipStatusMessage;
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
        };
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
