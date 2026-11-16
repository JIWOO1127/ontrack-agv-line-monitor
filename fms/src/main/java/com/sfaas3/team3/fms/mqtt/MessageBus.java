package com.sfaas3.team3.fms.mqtt;

/**
 * 브로커(Mosquitto :1883) 추상화. core/dispatch 는 이 인터페이스만 안다.
 *
 * <p>QoS1·영속 세션·ACL·LWT 는 실제 MQTT adapter 의 책임이며 이 인터페이스에는 없다.
 * 현재 구현은 InMemoryMessageBus(테스트/로컬) 뿐이고 실제 MQTT adapter 는 미구현이다.
 */
public interface MessageBus {

    void publish(String topic, String payload);

    /** filter 는 MQTT 와일드카드(+, #)를 지원한다. */
    void subscribe(String filter, Handler handler);

    @FunctionalInterface
    interface Handler {
        void onMessage(String topic, String payload);
    }
}
