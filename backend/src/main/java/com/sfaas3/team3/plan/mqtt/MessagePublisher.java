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

    /**
     * 지금 브로커에 연결되어 있는가. 기준정보 변경 알림(MasterDataChangedPublisher)이 재연결을 알아채 retained를 다시 보내는 데 쓴다.
     * 연결 상태를 모르는 구현(시험용 가짜)은 true.
     */
    default boolean isConnected() {
        return true;
    }
}
