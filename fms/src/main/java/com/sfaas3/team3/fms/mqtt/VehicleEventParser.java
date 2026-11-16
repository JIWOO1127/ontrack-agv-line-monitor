package com.sfaas3.team3.fms.mqtt;

import com.sfaas3.team3.fms.common.JsonSupport;
import tools.jackson.databind.JsonNode;

/**
 * `ontrack/v1/vehicle/event` 파서(interface.md §3.5). `BODY_REGISTERED` 와 `STEP` 두 가지.
 * 형식이 틀리거나 모르는 `event_type` 이면 {@link IllegalArgumentException}.
 */
public final class VehicleEventParser {
    private VehicleEventParser() {}

    public sealed interface VehicleEvent permits BodyRegistered, Step {
        String msgId();
    }

    public record BodyRegistered(String msgId, String bodyNo, String spec, String planId, int planSeq)
            implements VehicleEvent {}

    /** @param result 판정이 있는 공정의 END 에만 OK/NG, 나머지는 null */
    public record Step(String msgId, String bodyNo, String stepId, String phase, String result)
            implements VehicleEvent {}

    public static VehicleEvent parse(String json) {
        JsonNode n = JsonSupport.readObject(json);
        String msgId = JsonSupport.text(n, "msg_id");
        String type = JsonSupport.text(n, "event_type");
        String bodyNo = JsonSupport.text(n, "body_no");
        return switch (type) {
            case "BODY_REGISTERED" -> new BodyRegistered(msgId, bodyNo, JsonSupport.textOrNull(n, "spec"),
                    JsonSupport.text(n, "plan_id"), JsonSupport.integer(n, "plan_seq"));
            case "STEP" -> {
                String phase = JsonSupport.text(n, "phase");
                if (!phase.equals("ARRIVE") && !phase.equals("START") && !phase.equals("END")) {
                    throw new IllegalArgumentException("알 수 없는 phase: " + phase);
                }
                yield new Step(msgId, bodyNo, JsonSupport.text(n, "step_id"), phase,
                        JsonSupport.textOrNull(n, "result"));
            }
            default -> throw new IllegalArgumentException("알 수 없는 event_type: " + type);
        };
    }
}
