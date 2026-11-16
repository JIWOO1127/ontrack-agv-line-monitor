package com.sfaas3.team3.fms.mqtt;

import com.sfaas3.team3.fms.common.JsonSupport;
import java.util.Set;
import tools.jackson.databind.JsonNode;

/** `equip/{id}/status`(§3.1)와 `line/{zone}/status`(§3.4) 파서. 틀리면 {@link IllegalArgumentException}. */
public final class StatusParsers {
    private StatusParsers() {}

    /** @param state RUN·IDLE·STOP·FAULT. @param currentBodyNo 설비에 차가 없으면 null */
    public record EquipStatus(String msgId, String equipId, String state, String currentBodyNo) {
        public boolean faulted() {
            return state.equals("FAULT");
        }
    }

    /** @param state RUN·STOP·BLOCKED. @param occupied BF 만 의미 있음(없으면 -1) */
    public record LineStatus(String msgId, String zoneId, String state, int occupied, int capacity) {}

    public static EquipStatus parseEquip(String json) {
        JsonNode n = JsonSupport.readObject(json);
        String state = JsonSupport.text(n, "state");
        if (!Set.of("RUN", "IDLE", "STOP", "FAULT").contains(state)) {
            throw new IllegalArgumentException("알 수 없는 설비 state: " + state);
        }
        return new EquipStatus(JsonSupport.text(n, "msg_id"), JsonSupport.text(n, "equip_id"), state,
                JsonSupport.textOrNull(n, "current_body_no"));
    }

    public static LineStatus parseLine(String json) {
        JsonNode n = JsonSupport.readObject(json);
        String state = JsonSupport.text(n, "state");
        if (!Set.of("RUN", "STOP", "BLOCKED").contains(state)) {
            throw new IllegalArgumentException("알 수 없는 라인 state: " + state);
        }
        return new LineStatus(JsonSupport.text(n, "msg_id"), JsonSupport.text(n, "zone_id"), state,
                JsonSupport.has(n, "occupied") ? JsonSupport.integer(n, "occupied") : -1,
                JsonSupport.has(n, "capacity") ? JsonSupport.integer(n, "capacity") : -1);
    }
}
