package com.sfaas3.team3.plan.config;

import com.sfaas3.team3.plan.mqtt.MessagePublisher;
import com.sfaas3.team3.plan.mqtt.PahoMessagePublisher;
import com.sfaas3.team3.plan.mqtt.UnavailableMessagePublisher;
import com.sfaas3.team3.plan.repository.PlanRepository;
import com.sfaas3.team3.plan.service.PlanReleaseService;
import java.time.Clock;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 계획 발행(M10) 빈. MQTT는 M8과 같은 스위치(ontrack.tracking.enabled)를 따른다. 끄면 발행은 항상 503이다.
 * 발행 client_id 기본값은 ontrack-pub-서버번호. 구독(ontrack-서버번호)과 달라야 서로 끊지 않는다.
 */
@Configuration
public class PlanReleaseConfig {

    @Bean
    PlanReleaseService planReleaseService(PlanRepository planRepository, MessagePublisher planMessagePublisher) {
        return new PlanReleaseService(planRepository, planMessagePublisher, Clock.systemUTC());
    }

    @Bean(destroyMethod = "close")
    @ConditionalOnProperty(prefix = "ontrack.tracking", name = "enabled", havingValue = "true", matchIfMissing = true)
    MessagePublisher planMessagePublisher(
            @Value("${ontrack.mqtt.url}") String url,
            @Value("${ontrack.mqtt.publisher-client-id:ontrack-pub-${ONTRACK_SERVER_NO:1}}") String clientId,
            @Value("${ontrack.mqtt.publish-ack-timeout:5s}") Duration ackTimeout) {
        PahoMessagePublisher publisher = new PahoMessagePublisher(url, clientId, ackTimeout);
        publisher.start();
        return publisher;
    }

    @Bean
    @ConditionalOnProperty(prefix = "ontrack.tracking", name = "enabled", havingValue = "false")
    MessagePublisher unavailablePlanMessagePublisher() {
        return new UnavailableMessagePublisher();
    }
}
