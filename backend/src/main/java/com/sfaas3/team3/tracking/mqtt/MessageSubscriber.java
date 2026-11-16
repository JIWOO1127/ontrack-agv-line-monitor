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

    void close();
}
