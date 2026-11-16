package com.sfaas3.team3.common.realtime;

import org.springframework.context.annotation.Configuration;
import org.springframework.messaging.simp.config.ChannelRegistration;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;

/**
 * WebSocket(STOMP) 설정 (ADR-0008, interface.md §4, decision D-050, D-052).
 *
 * 보안:
 * - 연결 요청(HTTP GET /ws)은 SecurityConfig의 "그 밖의 요청은 로그인" 규칙을 그대로 탄다. 세션이 없으면 401.
 * - 허용 출처를 따로 적지 않으면 Spring은 같은 출처의 페이지만 받는다(다른 사이트에서 몰래 연결하는 것을 막음).
 * - 브라우저가 보내는 STOMP 프레임은 StompInboundGuard가 거른다(구독만 허용).
 */
@Configuration
@EnableWebSocketMessageBroker
public class WebSocketConfig implements WebSocketMessageBrokerConfigurer {

    @Override
    public void registerStompEndpoints(StompEndpointRegistry registry) {
        registry.addEndpoint("/ws"); // SockJS 없이 순수 WebSocket
    }

    @Override
    public void configureMessageBroker(MessageBrokerRegistry registry) {
        // 서버 메모리 안의 단순 브로커. 여러 대로 늘리면 RealtimePublisher를 Redis Pub/Sub로 바꾼다 (D-049)
        registry.enableSimpleBroker("/topic");
    }

    @Override
    public void configureClientInboundChannel(ChannelRegistration registration) {
        registration.interceptors(new StompInboundGuard());
    }
}
