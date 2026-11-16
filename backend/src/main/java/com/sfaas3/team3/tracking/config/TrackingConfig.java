package com.sfaas3.team3.tracking.config;

import com.sfaas3.team3.tracking.mqtt.MessageSubscriber;
import com.sfaas3.team3.tracking.mqtt.MqttSettings;
import com.sfaas3.team3.tracking.mqtt.PahoMessageSubscriber;
import com.sfaas3.team3.tracking.repository.JdbcTrackingRepository;
import com.sfaas3.team3.tracking.repository.JsonMasterDataProvider;
import com.sfaas3.team3.tracking.repository.TrackingRepository;
import com.sfaas3.team3.tracking.service.MasterDataProvider;
import com.sfaas3.team3.tracking.service.TrackingListener;
import com.sfaas3.team3.tracking.service.TrackingService;
import java.nio.file.Path;
import java.time.Clock;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 수집·실적(M8) 빈 조립. 모두 생성자 주입이다 (AGENTS.md §5).
 * ontrack.tracking.enabled=false면 만들지 않는다: DB·브로커 없이 뜨는 테스트(T3-6 API 테스트)를 위해서다 (decision D-045).
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "ontrack.tracking", name = "enabled", havingValue = "true", matchIfMissing = true)
public class TrackingConfig {

    /** 임시 구현: 기준정보 JSON 파일. M7(기준정보 DB·API)이 생기면 이 빈만 바꾼다 (decision D-042) */
    @Bean
    MasterDataProvider masterDataProvider(@Value("${ontrack.tracking.master-data-dir}") String dir) {
        return new JsonMasterDataProvider(Path.of(dir));
    }

    @Bean
    TrackingRepository trackingRepository(JdbcTemplate jdbcTemplate) {
        return new JdbcTrackingRepository(jdbcTemplate);
    }

    /**
     * Spring이 이 빈을 프록시로 감싸 TrackingService의 @Transactional이 동작한다.
     * 알림 받는 쪽(TrackingListener)은 4단계 WebSocket, M9 경보가 빈으로 더한다. 없으면 빈 목록.
     */
    @Bean
    TrackingService trackingService(MasterDataProvider masterDataProvider, TrackingRepository trackingRepository,
                                    ObjectProvider<TrackingListener> listeners) {
        return new TrackingService(masterDataProvider.load(), Clock.systemUTC(), trackingRepository,
                listeners.orderedStream().toList());
    }

    @Bean
    MqttSettings mqttSettings(@Value("${ontrack.mqtt.url}") String url,
                              @Value("${ontrack.mqtt.client-id}") String clientId,
                              @Value("${ontrack.mqtt.qos}") int qos) {
        return new MqttSettings(url, clientId, qos);
    }

    @Bean
    MessageSubscriber messageSubscriber(MqttSettings mqttSettings) {
        return new PahoMessageSubscriber(mqttSettings);
    }

    @Bean
    TrackingRunner trackingRunner(TrackingService trackingService, MessageSubscriber messageSubscriber) {
        return new TrackingRunner(trackingService, messageSubscriber);
    }
}
