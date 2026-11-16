package com.sfaas3.team3.common.realtime;

import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessageDeliveryException;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;

/**
 * 브라우저 → 서버 STOMP 프레임 검사 (decision D-052).
 * 화면은 받기만 하므로 SEND를 막는다. 막지 않으면 로그인한 누구나 /topic/equipments에 가짜 상태를 보내
 * 다른 관제 화면에 띄울 수 있다(단순 브로커는 받은 SEND를 구독자에게 그대로 돌린다).
 * 거부하면 예외 → 서버가 ERROR 프레임을 보내고 연결을 닫는다.
 */
class StompInboundGuard implements ChannelInterceptor {

    @Override
    public Message<?> preSend(Message<?> message, MessageChannel channel) {
        StompHeaderAccessor accessor = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
        if (accessor == null || accessor.getCommand() == null) {
            return message; // 하트비트 등 명령이 없는 프레임
        }
        StompCommand command = accessor.getCommand();
        switch (command) {
            // 연결 요청(HTTP)에서 이미 로그인을 확인했다. 한 번 더 확인해 둔다
            case CONNECT, STOMP -> {
                if (accessor.getUser() == null) {
                    throw new MessageDeliveryException("로그인이 필요합니다.");
                }
            }
            case SUBSCRIBE -> {
                String destination = accessor.getDestination();
                if (destination == null || !destination.startsWith(RealtimeChannels.PREFIX)) {
                    throw new MessageDeliveryException("구독할 수 없는 채널입니다.");
                }
            }
            case SEND -> throw new MessageDeliveryException("화면에서 보내는 메시지는 받지 않습니다.");
            default -> {
                // UNSUBSCRIBE, DISCONNECT 등은 그대로
            }
        }
        return message;
    }
}
