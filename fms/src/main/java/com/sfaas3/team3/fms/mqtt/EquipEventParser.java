package com.sfaas3.team3.fms.mqtt;

import com.sfaas3.team3.fms.common.JsonSupport;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.Optional;
import tools.jackson.databind.JsonNode;

/**
 * `equip/{id}/event` 파서(interface.md §3.3). FMS 가 쓰는 것은 키트 이벤트(`KIT_CONSUMED`, `KIT_SUPPLIED`)뿐이다.
 * 판정·고장 같은 다른 이벤트는 형식이 맞으면 {@link Optional#empty()}, 키트 이벤트인데 틀리면
 * {@link IllegalArgumentException}.
 */
public final class EquipEventParser {
    private EquipEventParser() {}

    /** @param stock 사용·보충한 <b>뒤</b>의 남은 수량. 시험 정책에서는 음수도 올 수 있다(D-074) */
    public record KitEvent(String msgId, Instant ts, String equipId, Type type, String kitCode, int stock) {
        public enum Type { CONSUMED, SUPPLIED }
    }

    public static Optional<KitEvent> parse(String json) {
        JsonNode n = JsonSupport.readObject(json);
        String eventType = JsonSupport.text(n, "event_type");
        KitEvent.Type type = switch (eventType) {
            case "KIT_CONSUMED" -> KitEvent.Type.CONSUMED;
            case "KIT_SUPPLIED" -> KitEvent.Type.SUPPLIED;
            default -> null;
        };
        if (type == null) {
            return Optional.empty();
        }
        return Optional.of(new KitEvent(JsonSupport.text(n, "msg_id"), instant(JsonSupport.text(n, "ts")),
                JsonSupport.text(n, "equip_id"), type, JsonSupport.text(n, "kit_code"),
                JsonSupport.integer(n, "stock")));
    }

    private static Instant instant(String ts) {
        try {
            return OffsetDateTime.parse(ts).toInstant();
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("ts 형식이 틀리다: " + ts, e);
        }
    }
}
