package com.sfaas3.team3.tracking.dto;

import static org.assertj.core.api.Assertions.assertThat;

import com.sfaas3.team3.tracking.service.HandleResult.Status;
import com.sfaas3.team3.tracking.service.TrackingService;
import com.sfaas3.team3.tracking.support.Messages;
import com.sfaas3.team3.tracking.support.MutableClock;
import com.sfaas3.team3.tracking.support.TestMasterData;
import java.time.Instant;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * 계약 테스트: 공유 fixture(docs/design/fixtures)가 M8의 메시지 record로 빠짐없이 읽히는가.
 * 보내는 쪽(재생기, 설비 DAS 등)과 받는 쪽(M8)이 같은 파일로 확인한다.
 */
class FixtureContractTest {

    /** 운영 파서는 모르는 필드를 무시하지만, 여기서는 record에 없는 필드가 있으면 실패하게 한다. */
    private static final JsonMapper STRICT = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build();

    static Stream<Arguments> ontrackFixtures() {
        return Stream.of(
                Arguments.of("equip-status", EquipStatusMessage.class),
                Arguments.of("equip-data", EquipDataMessage.class),
                Arguments.of("equip-event-judgment", EquipEventMessage.class),
                Arguments.of("equip-event-fault", EquipEventMessage.class),
                Arguments.of("equip-event-recover", EquipEventMessage.class),
                Arguments.of("equip-event-kit-consumed", EquipEventMessage.class),
                Arguments.of("equip-event-kit-supplied", EquipEventMessage.class),
                Arguments.of("line-status", LineStatusMessage.class),
                Arguments.of("vehicle-event-body-registered", VehicleEventMessage.class),
                Arguments.of("vehicle-event-step", VehicleEventMessage.class),
                Arguments.of("fms-task", FmsTaskMessage.class),
                Arguments.of("fms-task-kit-supply", FmsTaskMessage.class),
                Arguments.of("fms-assignment", FmsAssignmentMessage.class));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("ontrackFixtures")
    void OnTrack_fixture의_모든_필드가_record로_같은_값으로_읽힌다(String name, Class<?> type) {
        ObjectNode fixture = Messages.fixture(name);

        Object message = STRICT.treeToValue(fixture, type); // record에 없는 필드가 있으면 여기서 실패
        JsonNode readBack = STRICT.valueToTree(message);

        for (Map.Entry<String, JsonNode> field : fixture.properties()) {
            JsonNode expected = field.getValue();
            JsonNode actual = readBack.get(field.getKey());
            if (expected.isIntegralNumber()) {
                // 같은 값이어도 record 타입(Integer/Long)에 따라 IntNode·LongNode로 달라 노드끼리는 같지 않다. 값으로 비교한다.
                assertThat(actual).as("필드 %s", field.getKey()).isNotNull();
                assertThat(actual.isIntegralNumber()).as("필드 %s는 정수", field.getKey()).isTrue();
                assertThat(actual.bigIntegerValue()).as("필드 %s", field.getKey())
                        .isEqualTo(expected.bigIntegerValue());
                continue;
            }
            assertThat(actual)
                    .as("필드 %s", field.getKey())
                    .isEqualTo(expected);
        }
    }

    @Test
    void AGV_fixture에서_계약_3_9의_필드가_모두_읽힌다() {
        AgvStateMessage agv = STRICT.treeToValue(Messages.fixture("agv-state"), AgvStateMessage.class);

        assertThat(agv.headerId()).isEqualTo(1024L);
        assertThat(agv.timestamp()).isEqualTo("2026-11-16T01:15:30.12Z");
        assertThat(agv.version()).isEqualTo("2.1.0");
        assertThat(agv.manufacturer()).isEqualTo("ontrack");
        assertThat(agv.serialNumber()).isEqualTo("AGV-B01");
        assertThat(agv.orderId()).isEqualTo("T-000123");
        assertThat(agv.lastNodeId()).isEqualTo("D_S2");
        assertThat(agv.driving()).isFalse();
        assertThat(agv.agvPosition())
                .isEqualTo(new AgvStateMessage.AgvPosition(30.0, 23.8, 1.5708, "plant-east", true));
        assertThat(agv.batteryState()).isEqualTo(new AgvStateMessage.BatteryState(64.5, false));
        assertThat(agv.loads()).containsExactly(new AgvStateMessage.Load("PV5-261116-0003", "BODY"));
        assertThat(agv.errors()).isEmpty();
    }

    @Test
    void fixture_5종은_검사를_통과해_그대로_반영된다() {
        // fixture의 ts(10:15:30.120+09:00)를 받은 시각으로 둔다
        MutableClock clock = new MutableClock(Instant.parse("2026-11-16T01:15:30.120Z"));
        TrackingService service = new TrackingService(TestMasterData.basic(), clock);

        assertThat(handle(service, "ontrack/v1/equip/S2-EQ1/status", "equip-status")).isEqualTo(Status.ACCEPTED);
        assertThat(handle(service, "ontrack/v1/line/BF/status", "line-status")).isEqualTo(Status.ACCEPTED);
        assertThat(handle(service, Messages.VEHICLE_TOPIC, "vehicle-event-body-registered")).isEqualTo(Status.ACCEPTED);
        assertThat(handle(service, Messages.VEHICLE_TOPIC, "vehicle-event-step")).isEqualTo(Status.ACCEPTED);
        assertThat(handle(service, "uagv/v2/ontrack/AGV-B01/state", "agv-state")).isEqualTo(Status.ACCEPTED);
        assertThat(service.rejectedCount()).isZero();
    }

    @Test
    void 설비_event_5종과_data_fixture는_검사를_통과해_반영된다() { // T3-47
        MutableClock clock = new MutableClock(Instant.parse("2026-11-16T01:15:30.120Z"));
        TrackingService service = new TrackingService(TestMasterData.basic(), clock);

        assertThat(handle(service, "ontrack/v1/equip/Q-CV1/data", "equip-data")).isEqualTo(Status.ACCEPTED);
        for (String kind : new String[] {"judgment", "fault", "recover", "kit-consumed", "kit-supplied"}) {
            String fixture = "equip-event-" + kind;
            String topic = "ontrack/v1/equip/" + Messages.fixture(fixture).get("equip_id").asString() + "/event";
            assertThat(handle(service, topic, fixture)).as(fixture).isEqualTo(Status.ACCEPTED);
        }
        assertThat(service.rejectedCount()).isZero();
    }

    @Test
    void KIT_SUPPLY_fixture는_검사를_통과해_반영된다() {
        MutableClock clock = new MutableClock(Instant.parse("2026-11-18T09:50:00Z"));
        TrackingService service = new TrackingService(TestMasterData.basic(), clock);

        assertThat(handle(service, Messages.FMS_TASK_TOPIC, "fms-task-kit-supply"))
                .isEqualTo(Status.ACCEPTED);
        assertThat(service.rejectedCount()).isZero();
    }

    private static Status handle(TrackingService service, String topic, String fixture) {
        return service.handle(topic, Messages.fixture(fixture).toString()).status();
    }
}
