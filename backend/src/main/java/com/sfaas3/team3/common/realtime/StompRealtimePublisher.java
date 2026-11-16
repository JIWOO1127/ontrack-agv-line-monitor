package com.sfaas3.team3.common.realtime;

import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Component;

/**
 * 실시간 전송의 STOMP 단순 브로커 구현. 이 서버에 붙은 브라우저에게만 간다(서버 한 대 기준, decision D-049).
 */
@Component
public class StompRealtimePublisher implements RealtimePublisher {

    private final SimpMessagingTemplate messagingTemplate;

    public StompRealtimePublisher(SimpMessagingTemplate messagingTemplate) {
        this.messagingTemplate = messagingTemplate;
    }

    @Override
    public void publish(String channel, Object message) {
        // DTO를 JSON으로 바꿔 채널 구독자 모두에게 보낸다. 실제 전송은 브로커 스레드가 한다(여기서 기다리지 않음)
        messagingTemplate.convertAndSend(channel, message);
    }
}
