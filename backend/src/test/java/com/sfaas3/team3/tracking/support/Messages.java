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
import java.util.UUID;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * fixture 파일(docs/design/fixtures)을 바탕으로 테스트 메시지를 만든다.
 * fixture를 고쳐서 쓰므로, 계약 형식이 바뀌면 테스트도 같이 영향을 받는다.
 */
public final class Messages {

    /** Gradle은 backend 폴더에서 테스트를 돌리므로 한 칸 위가 저장소 루트다. */
    public static final Path FIXTURE_DIR = Path.of("..", "docs", "design", "fixtures");

    public static final String VEHICLE_TOPIC = "ontrack/v1/vehicle/event";

    private static final JsonMapper MAPPER = JsonMapper.builder().build();
    private static final DateTimeFormatter KST =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSXXX").withZone(ZoneOffset.ofHours(9));

    /** VDA 5050 timestamp 형식: UTC, 소수 2자리 (decision D-021) */
    private static final DateTimeFormatter VDA_UTC =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SS'Z'").withZone(ZoneOffset.UTC);

    private final Clock clock;

    public Messages(Clock clock) {
        this.clock = clock;
    }

    /** 토픽과 본문 한 쌍. 테스트에서 필드를 바꾸기 쉽게 ObjectNode로 둔다. */
    public record Msg(String topic, ObjectNode body) {

        public String json() {
            return MAPPER.writeValueAsString(body);
        }

        public Msg with(String field, String value) {
            ObjectNode copy = body.deepCopy();
            putNullable(copy, field, value);
            return new Msg(topic, copy);
        }

        public Msg with(String field, int value) {
            ObjectNode copy = body.deepCopy();
            copy.put(field, value);
            return new Msg(topic, copy);
        }

        public Msg without(String field) {
            ObjectNode copy = body.deepCopy();
            copy.remove(field);
            return new Msg(topic, copy);
        }

        /** 객체·배열·숫자 등 아무 JSON 값이나 넣는다 (설비 data의 values 검사용) */
        public Msg withJson(String field, String json) {
            ObjectNode copy = body.deepCopy();
            copy.set(field, MAPPER.readTree(json));
            return new Msg(topic, copy);
        }

        public Msg withNested(String parent, String field, double value) {
            ObjectNode copy = body.deepCopy();
            ((ObjectNode) copy.get(parent)).put(field, value);
            return new Msg(topic, copy);
        }

        public Msg onTopic(String otherTopic) {
            return new Msg(otherTopic, body);
        }
    }

    public Msg equipStatus(String equipId, String state) {
        ObjectNode node = fixture("equip-status");
        node.put("equip_id", equipId);
        node.put("state", state);
        return new Msg("ontrack/v1/equip/" + equipId + "/status", stamp(node));
    }

    /**
     * 설비 이벤트 (계약 3.3, T3-47). kind는 fixture 이름 끝: judgment, fault, recover, kit-consumed, kit-supplied.
     * 나머지 필드는 fixture 값(KIT-S2, NG03 등)
     */
    public Msg equipEvent(String equipId, String kind) {
        ObjectNode node = fixture("equip-event-" + kind);
        node.put("equip_id", equipId);
        return new Msg("ontrack/v1/equip/" + equipId + "/event", stamp(node));
    }

    /** 설비 값 (계약 3.2, T3-47). values는 fixture 값(Q-CV1 인버터 키) */
    public Msg equipData(String equipId) {
        ObjectNode node = fixture("equip-data");
        node.put("equip_id", equipId);
        return new Msg("ontrack/v1/equip/" + equipId + "/data", stamp(node));
    }

    public Msg lineStatus(String zoneId, String state, int occupied, int capacity) {
        ObjectNode node = fixture("line-status");
        node.put("zone_id", zoneId);
        node.put("state", state);
        node.put("occupied", occupied);
        node.put("capacity", capacity);
        return new Msg("ontrack/v1/line/" + zoneId + "/status", stamp(node));
    }

    public Msg register(String bodyNo, String spec) {
        ObjectNode node = fixture("vehicle-event-body-registered");
        node.put("body_no", bodyNo);
        node.put("spec", spec);
        return new Msg(VEHICLE_TOPIC, stamp(node));
    }

    public Msg step(String bodyNo, String stepId, String phase) {
        return stepWithResult(bodyNo, stepId, phase, null, null);
    }

    public Msg stepWithResult(String bodyNo, String stepId, String phase, String result, String ngCode) {
        ObjectNode node = fixture("vehicle-event-step");
        node.put("body_no", bodyNo);
        node.put("step_id", stepId);
        node.put("phase", phase);
        putNullable(node, "result", result);
        putNullable(node, "ng_code", ngCode);
        return new Msg(VEHICLE_TOPIC, stamp(node));
    }

    public static final String FMS_TASK_TOPIC = "ontrack/v1/fms/task";
    public static final String FMS_ASSIGNMENT_TOPIC = "ontrack/v1/fms/assignment";

    /** FMS task (계약 3.7). 나머지 필드는 fixture 값(AGV-B01, ST-BF-OUT → ST-S2-N 등) */
    public Msg fmsTask(String taskId, String status, int revision) {
        ObjectNode node = fixture("fms-task");
        node.put("task_id", taskId);
        node.put("status", status);
        node.put("revision", revision);
        return new Msg(FMS_TASK_TOPIC, stamp(node));
    }

    /** FMS 배정 (계약 3.8). 첫 배정처럼 prev_agv_id는 null, 이유 NEAREST */
    public Msg fmsAssignment(String taskId, String agvId) {
        ObjectNode node = fixture("fms-assignment");
        node.put("task_id", taskId);
        node.put("agv_id", agvId);
        node.putNull("prev_agv_id");
        node.put("reason", "NEAREST");
        node.put("detail", "가장 가까운 쉬는 AGV (21.5 m)");
        return new Msg(FMS_ASSIGNMENT_TOPIC, stamp(node));
    }

    /** VDA 5050 state. msg_id·ts 대신 headerId·timestamp(UTC)를 넣는다. */
    public Msg agvState(String agvId, long headerId) {
        ObjectNode node = fixture("agv-state");
        node.put("serialNumber", agvId);
        node.put("headerId", headerId);
        node.put("timestamp", VDA_UTC.format(clock.instant()));
        return new Msg("uagv/v2/ontrack/" + agvId + "/state", node);
    }

    public static ObjectNode fixture(String name) {
        try {
            String text = Files.readString(FIXTURE_DIR.resolve(name + ".json"));
            return (ObjectNode) MAPPER.readTree(text);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** 재생기처럼 보낼 때마다 새 msg_id와 지금 시각(+09:00)을 넣는다. */
    private ObjectNode stamp(ObjectNode node) {
        node.put("msg_id", UUID.randomUUID().toString());
        node.put("ts", kst(clock.instant()));
        return node;
    }

    public static String kst(Instant instant) {
        return KST.format(instant);
    }

    public static String kst(Instant instant, Duration shift) {
        return KST.format(instant.plus(shift));
    }

    private static void putNullable(ObjectNode node, String field, String value) {
        if (value == null) {
            node.putNull(field);
        } else {
            node.put(field, value);
        }
    }
}
