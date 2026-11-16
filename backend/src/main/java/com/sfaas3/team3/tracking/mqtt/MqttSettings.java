package com.sfaas3.team3.tracking.mqtt;

/**
 * MQTT 연결 설정. 값은 application.yml(ontrack.mqtt.*)과 환경 변수에서 온다.
 *
 * @param url      브로커 주소 (예: tcp://localhost:1883)
 * @param clientId 계약 1장 규칙 "프로그램-번호" → ontrack-서버번호. 같은 ID로 두 대가 붙으면 브로커가 서로 끊는다
 * @param qos      구독 QoS. 계약 1장대로 1
 */
public record MqttSettings(String url, String clientId, int qos) {
}
