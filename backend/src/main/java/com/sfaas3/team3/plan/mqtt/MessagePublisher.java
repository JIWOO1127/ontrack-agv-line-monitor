package com.sfaas3.team3.plan.mqtt;

/**
 * MQTT 발행 (외부 연결은 인터페이스 뒤에, AGENTS.md §5). 테스트는 가짜 구현을 쓴다.
 */
public interface MessagePublisher {

    /**
     * 보내고, QoS 1이면 브로커의 PUBACK까지 기다린다. 돌아오면 브로커가 받은 것이다.
     *
     * @throws PublishException 보내기 전 실패(NOT_SENT) 또는 PUBACK 시간 초과(UNCONFIRMED)
     */
    void publish(String topic, byte[] payload, int qos, boolean retained);
}
