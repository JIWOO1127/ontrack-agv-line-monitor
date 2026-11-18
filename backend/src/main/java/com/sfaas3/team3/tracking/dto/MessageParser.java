package com.sfaas3.team3.tracking.dto;

import java.util.regex.Pattern;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * MQTT 토픽을 보고 메시지 종류를 고르고, JSON을 record로 바꾼다.
 * 계약에 없는 필드가 더 와도 무시한다("필드를 더하는 것은 자유", 인터페이스 계약 3장).
 */
public class MessageParser {

    private static final Pattern EQUIP_STATUS = Pattern.compile("ontrack/v1/equip/[^/]+/status");
    private static final Pattern EQUIP_EVENT = Pattern.compile("ontrack/v1/equip/[^/]+/event");
    private static final Pattern EQUIP_DATA = Pattern.compile("ontrack/v1/equip/[^/]+/data");
    private static final Pattern LINE_STATUS = Pattern.compile("ontrack/v1/line/[^/]+/status");
    private static final String VEHICLE_EVENT = "ontrack/v1/vehicle/event";
    private static final Pattern AGV_STATE = Pattern.compile("uagv/v2/ontrack/[^/]+/state");
    private static final String FMS_TASK = "ontrack/v1/fms/task";
    private static final String FMS_ASSIGNMENT = "ontrack/v1/fms/assignment";

    private final JsonMapper mapper = JsonMapper.builder().build();

    public IncomingMessage parse(String topic, String payload) {
        Class<? extends IncomingMessage> type = typeOf(topic);
        try {
            return mapper.readValue(payload, type);
        } catch (JacksonException e) { // Jackson 3의 예외는 RuntimeException이다
            throw new RejectedMessageException(RejectReason.MALFORMED, e.getOriginalMessage());
        }
    }

    private static Class<? extends IncomingMessage> typeOf(String topic) {
        if (EQUIP_STATUS.matcher(topic).matches()) {
            return EquipStatusMessage.class;
        }
        if (EQUIP_EVENT.matcher(topic).matches()) {
            return EquipEventMessage.class;
        }
        if (EQUIP_DATA.matcher(topic).matches()) {
            return EquipDataMessage.class;
        }
        if (LINE_STATUS.matcher(topic).matches()) {
            return LineStatusMessage.class;
        }
        if (VEHICLE_EVENT.equals(topic)) {
            return VehicleEventMessage.class;
        }
        if (AGV_STATE.matcher(topic).matches()) {
            return AgvStateMessage.class;
        }
        if (FMS_TASK.equals(topic)) {
            return FmsTaskMessage.class;
        }
        if (FMS_ASSIGNMENT.equals(topic)) {
            return FmsAssignmentMessage.class;
        }
        throw new RejectedMessageException(RejectReason.UNKNOWN_TOPIC, topic);
    }
}
