package com.sfaas3.team3.tracking.mqtt;

import java.util.List;
import java.util.function.BiConsumer;

/**
 * 메시지 브로커 구독. 외부 연결이라 인터페이스 뒤에 둔다 (AGENTS.md §5, decision D-004).
 * 운영은 PahoMessageSubscriber(MQTT), 테스트는 가짜 구현이 메시지를 직접 넣는다.
 */
public interface MessageSubscriber {

    /**
     * 구독을 시작한다. 연결은 뒤에서 하고, 메시지가 오면 handler(토픽, 본문 JSON)를 부른다.
     *
     * @param topicFilters MQTT 토픽 필터 (+ 와일드카드 가능)
     */
    void subscribe(List<String> topicFilters, BiConsumer<String, String> handler);

    /**
     * 구독을 시작하고, 구독이 끝날 때마다(처음·다시 붙은 뒤) listener 에 알린다 (T3-73).
     * 기본 구현은 구독이 곧바로 끝나는 구현(테스트 가짜)용이다. 연결을 뒤에서 하는 구현은 덮어써야 한다.
     */
    default void subscribe(List<String> topicFilters, BiConsumer<String, String> handler,
                           SubscriptionListener listener) {
        subscribe(topicFilters, handler);
        listener.subscribed(false);
    }

    void close();

    /** 구독 상태 알림 (T3-73: 재동기화 요청은 구독이 끝난 뒤에 보내야 다시 오는 메시지를 받는다). */
    interface SubscriptionListener {
        /** 구독이 끝났다. @param reconnect 끊겼다가 다시 붙은 뒤의 구독이면 true */
        void subscribed(boolean reconnect);

        /** 브로커 연결이 끊겼다. 다시 붙는 것은 구현이 한다 */
        default void connectionLost() {
        }
    }
}
