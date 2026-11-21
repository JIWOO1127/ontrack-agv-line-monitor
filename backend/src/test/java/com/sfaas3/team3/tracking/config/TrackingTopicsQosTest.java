package com.sfaas3.team3.tracking.config;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * T3-106: 1초마다 다시 오는 현재값 토픽만 QoS 0 대상이다. 한 번만 오는 사건 토픽이 섞이면
 * 백엔드가 꺼진 동안 그 사건을 영영 잃는다.
 */
class TrackingTopicsQosTest {

    @Test
    void snapshotTopicsAreTheFourCurrentValueTopics() {
        assertThat(TrackingRunner.SNAPSHOT_TOPICS).containsExactlyInAnyOrder(
                "ontrack/v1/equip/+/status",
                "ontrack/v1/equip/+/data",
                "ontrack/v1/line/+/status",
                "uagv/v2/ontrack/+/state");
    }

    @Test
    void everySnapshotTopicIsSubscribed() {
        assertThat(TrackingRunner.TOPICS).containsAll(TrackingRunner.SNAPSHOT_TOPICS);
    }

    @Test
    void eventTopicsAreNotSnapshotTopics() {
        assertThat(TrackingRunner.SNAPSHOT_TOPICS).doesNotContain(
                "ontrack/v1/equip/+/event",
                "ontrack/v1/vehicle/event",
                "ontrack/v1/fms/task",
                "ontrack/v1/fms/assignment");
    }
}
