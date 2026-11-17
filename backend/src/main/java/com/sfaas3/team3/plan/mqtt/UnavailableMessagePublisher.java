package com.sfaas3.team3.plan.mqtt;

/** MQTT를 끈 설정(ontrack.tracking.enabled=false)에서 쓴다. 발행은 항상 보내기 전에 실패한다. */
public class UnavailableMessagePublisher implements MessagePublisher {

    @Override
    public void publish(String topic, byte[] payload, int qos, boolean retained) {
        throw new PublishException(PublishException.Kind.NOT_SENT, "MQTT를 끈 설정이다 (ontrack.tracking.enabled=false)");
    }

    @Override
    public boolean isConnected() {
        return false;
    }
}
