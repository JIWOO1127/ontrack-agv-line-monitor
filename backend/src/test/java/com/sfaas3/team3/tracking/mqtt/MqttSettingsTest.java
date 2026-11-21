package com.sfaas3.team3.tracking.mqtt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Set;
import org.junit.jupiter.api.Test;

/** T3-106: 현재값 토픽은 snapshotQos, 나머지(사건)는 qos 로 구독한다. */
class MqttSettingsTest {

    private static final String STATUS = "ontrack/v1/equip/+/status";
    private static final String EVENT = "ontrack/v1/vehicle/event";

    @Test
    void snapshotTopicUsesSnapshotQosAndOthersUseQos() {
        MqttSettings s = new MqttSettings("tcp://x:1883", "ontrack-1", 1, 0, Set.of(STATUS));

        assertThat(s.qosFor(STATUS)).isZero();
        assertThat(s.qosFor(EVENT)).isEqualTo(1);
    }

    @Test
    void snapshotQosOneRestoresTheOldBehaviour() {
        MqttSettings s = new MqttSettings("tcp://x:1883", "ontrack-1", 1, 1, Set.of(STATUS));

        assertThat(s.qosFor(STATUS)).isEqualTo(1);
        assertThat(s.qosFor(EVENT)).isEqualTo(1);
    }

    @Test
    void threeArgumentConstructorSubscribesEverythingWithOneQos() {
        MqttSettings s = new MqttSettings("tcp://x:1883", "ontrack-1", 1);

        assertThat(s.qosFor(STATUS)).isEqualTo(1);
        assertThat(s.qosFor(EVENT)).isEqualTo(1);
    }

    @Test
    void sameTopicAskedTwiceGivesTheSameQos() {
        MqttSettings s = new MqttSettings("tcp://x:1883", "ontrack-1", 1, 0, Set.of(STATUS));

        assertThat(s.qosFor(STATUS)).isEqualTo(s.qosFor(STATUS));
    }

    @Test
    void qosOutOfRangeIsRejected() {
        assertThatThrownBy(() -> new MqttSettings("tcp://x:1883", "ontrack-1", 3, 0, Set.of()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("qos");
        assertThatThrownBy(() -> new MqttSettings("tcp://x:1883", "ontrack-1", 1, -1, Set.of()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("snapshotQos");
    }

    @Test
    void nullSnapshotTopicsMeansNone() {
        MqttSettings s = new MqttSettings("tcp://x:1883", "ontrack-1", 1, 0, null);

        assertThat(s.snapshotTopics()).isEmpty();
        assertThat(s.qosFor(STATUS)).isEqualTo(1);
    }
}
