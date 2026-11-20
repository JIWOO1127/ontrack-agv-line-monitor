package com.sfaas3.team3.tracking.service;

import com.sfaas3.team3.tracking.domain.MasterData;
import com.sfaas3.team3.tracking.dto.AgvStateMessage;
import com.sfaas3.team3.tracking.dto.EquipDataMessage;
import com.sfaas3.team3.tracking.dto.EquipEventMessage;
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
import java.util.Map;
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
    /** 설비 이벤트 종류 (계약 3.3, T3-47) */
    static final Set<String> EQUIP_EVENT_TYPES =
            Set.of("JUDGMENT", "FAULT", "RECOVER", "KIT_CONSUMED", "KIT_SUPPLIED");
    /** 공통 코드 NG 코드. M8 기준정보에 공통 코드가 없어 상수로 둔다(운송 작업 상태와 같은 방식, T3-47) */
    static final Set<String> NG_CODES = Set.of("NG01", "NG02", "NG03", "NG04", "NG05", "NG06", "NG07");
    /** FMS task 종류 (계약 3.7) */
    static final Set<String> TASK_TYPES = Set.of("BODY_TRANSFER", "KIT_SUPPLY", "CHARGE");
    /**
     * 공통 코드 "운송 작업 상태"(REQUESTED~CANCELLED) + 계약 3.7의 PLANNED.
     * 시트는 REQUESTED, 계약·FMS는 PLANNED라 둘 다 받는다(어느 쪽으로 맞출지 확인 필요, decision D-066).
     */
    public static final Set<String> TASK_STATUSES = Set.of("PLANNED", "REQUESTED", "ASSIGNED", "TO_PICKUP",
            "LOADING", "TO_DROPOFF", "UNLOADING", "COMPLETED", "BLOCKED", "FAILED", "CANCELLED");
    /** 배정 이유 (계약 3.8). REASSIGN_AGV_STALLED는 T3-77(빈 채로 멈춘 AGV 재배정). DB CHECK는 V10 변경안 반영 뒤 저장된다 */
    private static final Set<String> ASSIGNMENT_REASONS =
            Set.of("NEAREST", "REASSIGN_CELL_FAULT", "REASSIGN_AGV_LOST", "REASSIGN_AGV_STALLED", "MANUAL");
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
            case EquipEventMessage m -> {
                require("msg_id", m.msgId());
                require("ts", m.ts());
                require("equip_id", m.equipId());
                require("event_type", m.eventType());
                known("equip_id", m.equipId(), masterData.equipIds());
                oneOf("event_type", m.eventType(), EQUIP_EVENT_TYPES);
                checkEquipEvent(m);
                yield parseTs(m.ts());
            }
            case EquipDataMessage m -> {
                require("msg_id", m.msgId());
                require("ts", m.ts());
                require("equip_id", m.equipId());
                require("values", m.values());
                known("equip_id", m.equipId(), masterData.equipIds());
                checkValues(m.values());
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
                atLeast("pickup_eta_s", m.pickupEtaS(), 0);
                atLeast("plan_seq", m.planSeq(), 1);
                atLeast("leg", m.leg(), 1);
                if ("KIT_SUPPLY".equals(m.type())) {
                    require("kit_code", m.kitCode());
                    require("qty", m.qty());
                }
                if (m.kitCode() != null) {
                    known("kit_code", m.kitCode(), masterData.kitCodes());
                }
                atLeast("qty", m.qty(), 1);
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

    /** event_type별 필드 (계약 3.3 표). event_type은 이미 5개 중 하나다 */
    private void checkEquipEvent(EquipEventMessage m) {
        switch (m.eventType()) {
            case "JUDGMENT" -> {
                require("body_no", m.bodyNo());
                require("result", m.result());
                oneOf("result", m.result(), RESULTS);
                if ("NG".equals(m.result())) {
                    require("ng_code", m.ngCode());
                    oneOf("ng_code", m.ngCode(), NG_CODES);
                } else if (m.ngCode() != null) { // OK인데 NG 코드가 있으면 어느 쪽이 맞는지 모른다
                    throw reject(RejectReason.INVALID_VALUE, "result=OK인데 ng_code=" + m.ngCode());
                }
            }
            case "FAULT" -> require("alarm_code", m.alarmCode());
            case "RECOVER" -> {
                // alarm_code는 계약상 null. 값이 와도 거부하지 않고 버린다(복구 이벤트를 잃지 않게, decision 참고)
            }
            // stock은 시뮬레이터가 계산한 처리 직후 잔량이라 음수(결품 허용)도 받는다 (T3-64, OpenAPI v0.1.1)
            case "KIT_CONSUMED" -> {
                require("body_no", m.bodyNo());
                require("kit_code", m.kitCode());
                require("stock", m.stock());
                known("kit_code", m.kitCode(), masterData.kitCodes());
                knownKitStock(m);
            }
            case "KIT_SUPPLIED" -> {
                require("kit_code", m.kitCode());
                require("qty", m.qty());
                require("stock", m.stock());
                known("kit_code", m.kitCode(), masterData.kitCodes());
                knownKitStock(m);
                atLeast("qty", m.qty(), 1);
            }
            default -> throw reject(RejectReason.INVALID_VALUE, "event_type=" + m.eventType());
        }
    }

    /** 설비의 구역(설비 시트)과 키트가 재고 기준 시트에 있는 조합이어야 한다 (T3-64). 없으면 재고에 둘 곳이 없다 */
    private void knownKitStock(EquipEventMessage m) {
        String zoneId = masterData.zoneOf(m.equipId()).orElse(null);
        if (zoneId == null || masterData.kitPolicy(zoneId, m.kitCode()).isEmpty()) {
            throw reject(RejectReason.UNKNOWN_ID,
                    "재고 기준에 없는 셀·키트 equip_id=" + m.equipId() + " zone_id=" + zoneId + " kit_code=" + m.kitCode());
        }
    }

    /**
     * 설비 값: 비어 있으면 안 되고(마지막 값을 빈 값으로 지우지 않게), 값은 숫자·참거짓·글자·null만.
     * null은 "값 모름"(태그 하나를 못 읽음)이라 받는다. 키는 설비마다 달라 검사하지 않는다 (T3-47).
     */
    private static void checkValues(Map<String, Object> values) {
        if (values.isEmpty()) {
            throw reject(RejectReason.INVALID_VALUE, "values={}");
        }
        for (Map.Entry<String, Object> e : values.entrySet()) {
            Object v = e.getValue();
            if (v != null && !(v instanceof Number || v instanceof Boolean || v instanceof String)) { // 객체·배열
                throw reject(RejectReason.INVALID_VALUE, "values." + e.getKey() + "=" + v);
            }
        }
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
