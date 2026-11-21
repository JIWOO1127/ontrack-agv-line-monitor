package com.sfaas3.team3.tracking.mqtt;

import java.util.Set;

/**
 * MQTT 연결 설정. 값은 application.yml(ontrack.mqtt.*)과 환경 변수에서 온다.
 *
 * @param url            브로커 주소 (예: tcp://localhost:1883)
 * @param clientId       계약 1장 규칙 "프로그램-번호" → ontrack-서버번호. 같은 ID로 두 대가 붙으면 브로커가 서로 끊는다
 * @param qos            사건 토픽의 구독 QoS. 계약 1장대로 1
 * @param snapshotQos    현재값 토픽의 구독 QoS (T3-106). 기본 0: 브로커가 꺼진 동안 쌓지 않는다. 1이면 예전 동작
 * @param snapshotTopics 현재값 토픽 필터(1초마다 다시 오는 것). 이 목록에 없는 토픽은 qos 로 구독한다
 */
public record MqttSettings(String url, String clientId, int qos, int snapshotQos, Set<String> snapshotTopics) {

    public MqttSettings {
        checkQos("qos", qos);
        checkQos("snapshotQos", snapshotQos);
        snapshotTopics = snapshotTopics == null ? Set.of() : Set.copyOf(snapshotTopics);
    }

    /** 모든 토픽을 같은 QoS 로 구독한다(현재값 구분 없음). */
    public MqttSettings(String url, String clientId, int qos) {
        this(url, clientId, qos, qos, Set.of());
    }

    /** 이 토픽 필터를 구독할 QoS. 전달 QoS 는 발행·구독 중 낮은 쪽이라, 발행 쪽은 바꿀 필요가 없다. */
    public int qosFor(String topicFilter) {
        return snapshotTopics.contains(topicFilter) ? snapshotQos : qos;
    }

    private static void checkQos(String name, int value) {
        if (value < 0 || value > 2) {
            throw new IllegalArgumentException(name + " 는 0~2 여야 한다: " + value);
        }
    }
}
