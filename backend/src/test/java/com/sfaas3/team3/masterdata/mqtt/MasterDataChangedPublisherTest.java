package com.sfaas3.team3.masterdata.mqtt;

import static org.assertj.core.api.Assertions.assertThat;

import com.sfaas3.team3.plan.mqtt.MessagePublisher;
import com.sfaas3.team3.plan.mqtt.PublishException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/**
 * MQTT ontrack/v1/master-data/changed 발행 규칙 (master-data-admin.md 5장). 발행 스레드 없이 syncNow를 직접 부른다.
 */
class MasterDataChangedPublisherTest {

    static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-17T01:15:30.123Z"), ZoneOffset.UTC);

    /** 브로커 대신: 받은 메시지를 기록하고, 연결·실패를 시험이 정한다 */
    static class FakeBroker implements MessagePublisher {
        final List<Sent> sent = new CopyOnWriteArrayList<>(); // 발행 스레드가 쓰고 시험 스레드가 읽는다
        boolean connected = true;
        PublishException.Kind failWith;

        record Sent(String topic, Map<String, Object> body, int qos, boolean retained) {
        }

        @Override
        @SuppressWarnings("unchecked")
        public void publish(String topic, byte[] payload, int qos, boolean retained) {
            if (failWith != null) {
                throw new PublishException(failWith, "시험 실패");
            }
            sent.add(new Sent(topic, JsonMapper.builder().build()
                    .readValue(new String(payload, StandardCharsets.UTF_8), Map.class), qos, retained));
        }

        @Override
        public boolean isConnected() {
            return connected;
        }

        List<Long> versions() {
            return sent.stream().map(s -> ((Number) s.body().get("version")).longValue()).toList();
        }
    }

    final FakeBroker broker = new FakeBroker();
    final AtomicLong committed = new AtomicLong(1);
    final MasterDataChangedPublisher publisher =
            new MasterDataChangedPublisher(broker, committed::get, CLOCK, Duration.ofSeconds(5));

    @Test
    void 지금_커밋된_버전을_QoS_1_retained로_계약_모양대로_보낸다() {
        committed.set(2);

        assertThat(publisher.syncNow()).isEqualTo(2);

        FakeBroker.Sent s = broker.sent.getFirst();
        assertThat(s.topic()).isEqualTo("ontrack/v1/master-data/changed");
        assertThat(s.qos()).isEqualTo(1);
        assertThat(s.retained()).isTrue();
        assertThat(s.body()).containsOnlyKeys("msg_id", "ts", "version")
                .containsEntry("version", 2)
                .containsEntry("ts", "2026-11-17T10:15:30.123+09:00");
        assertThat((String) s.body().get("msg_id")).matches("[0-9a-f-]{36}");
    }

    @Test
    void 같은_버전을_여러_번_요청해도_한_번만_보낸다() {
        publisher.syncNow();
        publisher.syncNow();
        publisher.syncNow();

        assertThat(broker.versions()).containsExactly(1L);
    }

    @Test
    void 기준정보가_없는_버전_0은_보내지_않는다() {
        committed.set(0);

        assertThat(publisher.syncNow()).isZero();
        assertThat(broker.sent).isEmpty();
    }

    @Test
    void 브로커가_실패하면_다음_확인_때_그때의_최신_버전으로_보내고_옛_버전은_보내지_않는다() {
        committed.set(2);
        broker.failWith = PublishException.Kind.UNCONFIRMED;
        assertThat(publisher.syncNow()).isZero();

        committed.set(3); // 실패한 동안 버전이 또 바뀌었다
        broker.failWith = null;
        assertThat(publisher.syncNow()).isEqualTo(3);
        publisher.syncNow();

        assertThat(broker.versions()).containsExactly(3L);
    }

    @Test
    void 연결이_없으면_보내지_않고_다시_붙으면_최신_버전을_보낸다() {
        broker.connected = false;
        committed.set(4);
        assertThat(publisher.syncNow()).isZero();

        broker.connected = true;
        assertThat(publisher.syncNow()).isEqualTo(4);
        assertThat(broker.versions()).containsExactly(4L);
    }

    @Test
    void 끊겼다_다시_붙으면_retained가_사라졌을_수_있어_같은_버전도_한_번_더_보낸다() {
        publisher.syncNow();
        broker.connected = false;
        publisher.syncNow();
        broker.connected = true;
        publisher.syncNow();
        publisher.syncNow();

        assertThat(broker.versions()).containsExactly(1L, 1L);
        assertThat(broker.sent.get(0).body().get("msg_id")).isNotEqualTo(broker.sent.get(1).body().get("msg_id"));
    }

    @Test
    void 커밋_버전이_이미_보낸_버전보다_낮아지면_retained를_덮지_않는다() {
        committed.set(5);
        publisher.syncNow();
        committed.set(3); // 저장소가 되돌아감(표를 지움 등). 낮은 버전으로 덮으면 받는 쪽이 새 버전을 버린다
        broker.connected = false;
        publisher.syncNow();
        broker.connected = true;

        assertThat(publisher.syncNow()).isZero();
        assertThat(broker.versions()).containsExactly(5L);
        assertThat(publisher.sentVersion()).isEqualTo(5);
    }

    @Test
    void 요청이_섞여_와도_보낸_버전은_늘어나기만_한다() throws Exception {
        MasterDataChangedPublisher threaded =
                new MasterDataChangedPublisher(broker, committed::get, CLOCK, Duration.ofHours(1));
        try {
            for (int v = 2; v <= 50; v++) {
                committed.set(v);
                threaded.requestPublish();
            }
            long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
            while (System.nanoTime() < deadline && threaded.sentVersion() < 50) {
                Thread.sleep(10);
            }
        } finally {
            threaded.close();
        }
        List<Long> versions = List.copyOf(broker.versions());
        assertThat(versions).isSorted().doesNotHaveDuplicates().endsWith(50L);
    }
}
