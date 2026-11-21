package com.sfaas3.team3.alert.support;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/** 경보 API 테스트: 경보 저장소를 메모리 가짜로 바꾼다(DB 없이). TrackingWebTestConfig·FakeUserRepositoryConfig와 함께 쓴다 */
@TestConfiguration
public class AlertWebTestConfig {

    @Bean
    @Primary
    InMemoryAlertRepository inMemoryAlertRepository() {
        return new InMemoryAlertRepository();
    }

    /** 여유시간 이력 저장소도 메모리 가짜 (T3-100). 1초 판정이 쓰는 이력도 여기에 쌓인다 */
    @Bean
    @Primary
    InMemoryLineMarginRepository inMemoryLineMarginRepository() {
        return new InMemoryLineMarginRepository();
    }
}
