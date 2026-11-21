package com.sfaas3.team3.tracking.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.sfaas3.team3.plan.mqtt.MessagePublisher;
import com.sfaas3.team3.plan.mqtt.PublishException;
import com.sfaas3.team3.tracking.repository.TrackingRepository;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** T3-73: OnTrack 이 켜지면 FMS 에 resync-request {msg_id, ts, since} 를 보낸다. since = 마지막 fms_task.ts. */
class ResyncRequestServiceTest {
    static final JsonMapper JSON = JsonMapper.builder().build();
    static final Instant NOW = Instant.parse("2026-11-19T01:05:00Z");
    final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);

    /** 보낸 것을 모으는 가짜. failures 만큼 먼저 실패한다. */
    static final class FakePublisher implements MessagePublisher {
        record Sent(String topic, String payload, int qos, boolean retained) {}

        final List<Sent> sent = new ArrayList<>();
        int failures;
        boolean connected = true;

        @Override
        public void publish(String topic, byte[] payload, int qos, boolean retained) {
            if (failures > 0) {
                failures--;
                throw new PublishException(PublishException.Kind.NOT_SENT, "down");
            }
            sent.add(new Sent(topic, new String(payload, StandardCharsets.UTF_8), qos, retained));
        }

        @Override
        public boolean isConnected() {
            return connected;
        }
    }

    /** 마지막 fms_task.ts 만 답하는 가짜 저장소(나머지는 NONE 과 같이 아무것도 하지 않는다). */
    static TrackingRepository lastTs(Instant ts) {
        TrackingRepository none = TrackingRepository.NONE;
        return new TrackingRepository() {
            @Override
            public void saveVehicle(com.sfaas3.team3.tracking.domain.Vehicle v,
                                    com.sfaas3.team3.tracking.domain.WorkOrderEvent e) {
            }

            @Override
            public void saveEquipment(com.sfaas3.team3.tracking.domain.EquipmentState s,
                                      com.sfaas3.team3.tracking.domain.EquipmentEvent e) {
            }

            @Override
            public void saveLine(com.sfaas3.team3.tracking.domain.LineState s) {
            }

            @Override
            public void saveAgv(com.sfaas3.team3.tracking.domain.AgvStatus s) {
            }

            @Override
            public com.sfaas3.team3.tracking.repository.TrackingSnapshot loadAll() {
                return none.loadAll();
            }

            @Override
            public Optional<Instant> lastTaskTs() {
                return Optional.ofNullable(ts);
            }
        };
    }

    @Test
    void sendsOneRequestWithSinceFromTheLastTaskTs() throws Exception {
        FakePublisher pub = new FakePublisher();
        Instant last = Instant.parse("2026-11-19T00:40:12.345Z");
        ResyncRequestService service = new ResyncRequestService(lastTs(last), pub, clock);
        assertThat(service.send(service.prepare())).isTrue();

        assertThat(pub.sent).hasSize(1);
        FakePublisher.Sent s = pub.sent.get(0);
        assertThat(s.topic()).isEqualTo("ontrack/v1/ontrack/resync-request");
        assertThat(s.qos()).isEqualTo(1);
        assertThat(s.retained()).isFalse();
        JsonNode n = JSON.readTree(s.payload());
        assertThat(n.get("msg_id").asString()).isNotBlank();
        assertThat(OffsetDateTime.parse(n.get("ts").asString()).toInstant()).isEqualTo(NOW);
        assertThat(n.get("ts").asString()).endsWith("+09:00"); // 계약 §1 시각은 KST
        assertThat(OffsetDateTime.parse(n.get("since").asString()).toInstant()).isEqualTo(last);
    }

    @Test
    void sinceIsNullWhenThereIsNoTaskYet() throws Exception {
        FakePublisher pub = new FakePublisher();
        ResyncRequestService service = new ResyncRequestService(lastTs(null), pub, clock);
        service.send(service.prepare());
        assertThat(JSON.readTree(pub.sent.get(0).payload()).get("since").isNull()).isTrue();
    }

    @Test
    void failedPublishReturnsFalseAndTheRetryKeepsTheSameMsgId() throws Exception {
        FakePublisher pub = new FakePublisher();
        pub.failures = 1;
        ResyncRequestService service = new ResyncRequestService(lastTs(null), pub, clock);
        ResyncRequestService.Request request = service.prepare();
        assertThat(service.send(request)).isFalse();
        assertThat(service.send(request)).isTrue();
        assertThat(service.send(request)).isTrue();
        // PUBACK 시간 초과면 브로커가 받았을 수도 있다: 같은 msg_id 로 다시 보내 FMS 가 한 번만 처리하게 한다
        assertThat(pub.sent).extracting(s -> JSON.readTree(s.payload()).get("msg_id").asString())
                .containsOnly(JSON.readTree(pub.sent.get(0).payload()).get("msg_id").asString());
    }

    @Test
    void sinceIsReadWhenPreparedNotWhenSentAndEachRequestHasItsOwnMsgId() throws Exception {
        FakePublisher pub = new FakePublisher();
        Instant[] last = {Instant.parse("2026-11-20T09:37:40.473Z")};
        TrackingRepository moving = new TrackingRepository() {
            @Override
            public void saveVehicle(com.sfaas3.team3.tracking.domain.Vehicle v,
                                    com.sfaas3.team3.tracking.domain.WorkOrderEvent e) {
            }

            @Override
            public void saveEquipment(com.sfaas3.team3.tracking.domain.EquipmentState s,
                                      com.sfaas3.team3.tracking.domain.EquipmentEvent e) {
            }

            @Override
            public void saveLine(com.sfaas3.team3.tracking.domain.LineState s) {
            }

            @Override
            public void saveAgv(com.sfaas3.team3.tracking.domain.AgvStatus s) {
            }

            @Override
            public com.sfaas3.team3.tracking.repository.TrackingSnapshot loadAll() {
                return TrackingRepository.NONE.loadAll();
            }

            @Override
            public Optional<Instant> lastTaskTs() {
                return Optional.of(last[0]);
            }
        };
        ResyncRequestService service = new ResyncRequestService(moving, pub, clock);
        ResyncRequestService.Request first = service.prepare();
        last[0] = Instant.parse("2026-11-20T09:47:47.600Z"); // 준비 뒤 실시간 메시지가 저장됨
        service.send(first);
        service.send(service.prepare());

        assertThat(OffsetDateTime.parse(JSON.readTree(pub.sent.get(0).payload()).get("since").asString())
                .toInstant()).isEqualTo(Instant.parse("2026-11-20T09:37:40.473Z"));
        assertThat(JSON.readTree(pub.sent.get(1).payload()).get("msg_id").asString())
                .isNotEqualTo(JSON.readTree(pub.sent.get(0).payload()).get("msg_id").asString());
    }

    @Test
    void doesNotTryWhileThePublisherIsNotConnected() {
        FakePublisher pub = new FakePublisher();
        pub.connected = false;
        ResyncRequestService service = new ResyncRequestService(lastTs(null), pub, clock);
        assertThat(service.send(service.prepare())).isFalse();
        assertThat(pub.sent).isEmpty();
    }
}
