package com.sfaas3.team3.tracking.support;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.databind.node.StringNode;

/**
 * 재생기(tools/replay/replay.py)의 시나리오 파일을 가짜 시계로 재생한다. 브로커 없이 받는 쪽에 바로 넣는다.
 *
 * 재생기와 같게 동작하는 것만 둔다:
 * - fixture를 바탕으로 set의 필드를 덮어쓴다. 문자열의 {yymmdd}는 그날(KST) 날짜로 바꾼다
 * - 토픽은 payload의 ID로 만든다. 보낼 때마다 새 msg_id·ts(+09:00), AGV는 headerId(토픽마다 1씩)·timestamp(UTC)
 * - 상태 토픽(설비·라인 status, AGV state)은 1초마다 마지막 값을 다시 보낸다
 * 1초 단위로만 돈다(at은 정수). resend·mute는 지원하지 않는다(쓰는 장면이 생기면 더한다).
 */
public final class ScenarioPlayer {

    private static final JsonMapper MAPPER = JsonMapper.builder().build();
    private static final DateTimeFormatter KST_TS =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSXXX").withZone(ZoneOffset.ofHours(9));
    private static final DateTimeFormatter VDA_UTC =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SS'Z'").withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter YYMMDD = DateTimeFormatter.ofPattern("yyMMdd").withZone(ZoneOffset.ofHours(9));

    /** replay.py FIXTURE_KINDS와 같은 토픽 틀 */
    private static final Map<String, String> TOPICS = Map.of(
            "equip-status", "ontrack/v1/equip/{equip_id}/status",
            "line-status", "ontrack/v1/line/{zone_id}/status",
            "vehicle-event-body-registered", "ontrack/v1/vehicle/event",
            "vehicle-event-step", "ontrack/v1/vehicle/event",
            "agv-state", "uagv/v2/ontrack/{serialNumber}/state");
    private static final Set<String> HEARTBEAT = Set.of("equip-status", "line-status", "agv-state");

    private record Step(int at, String fixture, ObjectNode set, double tsShift) {
    }

    private final List<Step> steps;
    private final Clock clock;
    private final BiConsumer<String, String> sink;
    private final Map<String, String> fixtureOfTopic = new LinkedHashMap<>(); // 상태 토픽 → fixture 이름
    private final Map<String, ObjectNode> latest = new HashMap<>();           // 상태 토픽 → 마지막 값(머리 없음)
    private final Map<String, Long> headerIds = new HashMap<>();
    private int next;

    private ScenarioPlayer(List<Step> steps, Clock clock, BiConsumer<String, String> sink) {
        this.steps = steps;
        this.clock = clock;
        this.sink = sink;
    }

    /**
     * @param sink (토픽, JSON 문자열)을 받는 쪽. 예: TrackingService::handle
     */
    public static ScenarioPlayer load(Path scenario, Clock clock, BiConsumer<String, String> sink) {
        List<Step> steps = new ArrayList<>();
        try {
            int lineNo = 0;
            for (String raw : Files.readAllLines(scenario)) {
                lineNo++;
                String text = raw.strip();
                if (text.isEmpty() || text.startsWith("#")) {
                    continue;
                }
                JsonNode obj = MAPPER.readTree(text);
                if (!obj.has("fixture")) {
                    throw new IllegalArgumentException(lineNo + "번째 줄: resend·mute는 지원하지 않는다");
                }
                JsonNode at = obj.get("at");
                if (!at.canConvertToExactIntegral()) {
                    throw new IllegalArgumentException(lineNo + "번째 줄: at은 정수 초만 지원한다");
                }
                ObjectNode set = obj.has("set") ? (ObjectNode) obj.get("set") : MAPPER.createObjectNode();
                double shift = obj.has("ts_shift") ? obj.get("ts_shift").asDouble() : 0;
                steps.add(new Step(at.asInt(), obj.get("fixture").asString(), set, shift));
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return new ScenarioPlayer(List.copyOf(steps), clock, sink);
    }

    public int lastAt() {
        return steps.isEmpty() ? 0 : steps.getLast().at();
    }

    /** 시작 후 t초: 그 초의 줄을 보내고, 이번 초에 보내지 않은 상태 토픽은 마지막 값을 다시 보낸다 */
    public void playSecond(int t) {
        Instant now = clock.instant();
        Set<String> sentNow = new HashSet<>();
        while (next < steps.size() && steps.get(next).at() <= t) {
            Step step = steps.get(next++);
            ObjectNode msg = Messages.fixture(step.fixture());
            step.set().properties().forEach(e -> msg.set(e.getKey(), fillDate(e.getValue().deepCopy(), now)));
            String topic = topic(step.fixture(), msg);
            if (HEARTBEAT.contains(step.fixture())) {
                fixtureOfTopic.put(topic, step.fixture());
                latest.put(topic, msg.deepCopy());
                sentNow.add(topic);
            }
            send(step.fixture(), topic, msg, now.plus(Duration.ofMillis(Math.round(step.tsShift() * 1000))));
        }
        for (Map.Entry<String, String> e : fixtureOfTopic.entrySet()) {
            if (!sentNow.contains(e.getKey())) {
                send(e.getValue(), e.getKey(), latest.get(e.getKey()).deepCopy(), now);
            }
        }
    }

    private void send(String fixture, String topic, ObjectNode msg, Instant moment) {
        if ("agv-state".equals(fixture)) {
            long id = headerIds.merge(topic, 1L, Long::sum) - 1; // 0부터
            msg.put("headerId", id);
            msg.put("timestamp", VDA_UTC.format(moment));
        } else {
            msg.put("msg_id", UUID.randomUUID().toString());
            msg.put("ts", KST_TS.format(moment));
        }
        sink.accept(topic, MAPPER.writeValueAsString(msg));
    }

    private static String topic(String fixture, ObjectNode msg) {
        String topic = TOPICS.get(fixture);
        if (topic == null) {
            throw new IllegalArgumentException("없는 fixture: " + fixture);
        }
        for (String field : List.of("equip_id", "zone_id", "serialNumber")) {
            if (msg.has(field)) {
                topic = topic.replace("{" + field + "}", msg.get(field).asString());
            }
        }
        return topic;
    }

    private static JsonNode fillDate(JsonNode value, Instant now) {
        if (value.isString()) {
            return StringNode.valueOf(value.asString().replace("{yymmdd}", YYMMDD.format(now)));
        }
        if (value.isObject()) {
            ObjectNode obj = (ObjectNode) value;
            obj.properties().forEach(e -> obj.set(e.getKey(), fillDate(e.getValue(), now)));
            return obj;
        }
        if (value.isArray()) {
            ArrayNode array = (ArrayNode) value;
            for (int i = 0; i < array.size(); i++) {
                array.set(i, fillDate(array.get(i), now));
            }
            return array;
        }
        return value;
    }
}
