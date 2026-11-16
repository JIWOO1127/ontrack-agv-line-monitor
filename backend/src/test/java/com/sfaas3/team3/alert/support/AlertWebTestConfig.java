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
}
