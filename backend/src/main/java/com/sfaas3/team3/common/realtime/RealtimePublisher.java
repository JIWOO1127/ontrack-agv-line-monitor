package com.sfaas3.team3.common.realtime;

/**
 * 화면으로 실시간 값을 보낸다. 외부 연결이라 인터페이스 뒤에 둔다 (AGENTS.md §5).
 * 지금 구현은 Spring STOMP 단순 브로커(StompRealtimePublisher, 서버 한 대).
 * OnTrack을 여러 대 띄우면 Redis Pub/Sub 구현으로 바꾼다 (decision D-049).
 * M8(설비·구역·차량·AGV)이 쓰고, M9(정지 권고)도 같은 통로를 쓴다.
 */
@FunctionalInterface
public interface RealtimePublisher {

    /**
     * @param channel RealtimeChannels의 채널 이름
     * @param message 보낼 값(DTO). JSON으로 바뀐다
     */
    void publish(String channel, Object message);
}
