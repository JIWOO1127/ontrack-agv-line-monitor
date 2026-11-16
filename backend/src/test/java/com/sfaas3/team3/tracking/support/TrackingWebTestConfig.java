package com.sfaas3.team3.tracking.support;

import com.sfaas3.team3.tracking.mqtt.MessageSubscriber;
import com.sfaas3.team3.tracking.repository.TrackingRepository;
import java.util.List;
import java.util.function.BiConsumer;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/**
 * M8을 켜되(ontrack.tracking.enabled=true) DB·브로커 없이 띄운다. 조회 API·WebSocket 테스트용.
 * 기준정보는 M7 기준정보 모듈이 읽는 실제 JSON(docs/design/master-data, 테스트 기본값) (decision D-055).
 * 저장소는 아무것도 안 함(복구할 것 없음), 구독기는 아무것도 안 받음.
 * 메시지는 테스트가 TrackingService.handle()을 직접 불러 넣는다. FakeUserRepositoryConfig와 함께 쓴다.
 */
@TestConfiguration
public class TrackingWebTestConfig {

    @Bean
    @Primary
    TrackingRepository noOpTrackingRepository() {
        return TrackingRepository.NONE;
    }

    @Bean
    @Primary
    MessageSubscriber noOpSubscriber() {
        return new MessageSubscriber() {
            @Override
            public void subscribe(List<String> topics, BiConsumer<String, String> handler) {
            }

            @Override
            public void close() {
            }
        };
    }
}
