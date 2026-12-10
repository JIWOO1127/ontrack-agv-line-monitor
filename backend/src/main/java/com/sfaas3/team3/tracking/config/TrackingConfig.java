package com.sfaas3.team3.tracking.config;

import com.sfaas3.team3.common.realtime.RealtimePublisher;
import com.sfaas3.team3.plan.mqtt.MessagePublisher;
import com.sfaas3.team3.tracking.mqtt.MessageSubscriber;
import com.sfaas3.team3.tracking.mqtt.MqttSettings;
import com.sfaas3.team3.tracking.mqtt.PahoMessageSubscriber;
import com.sfaas3.team3.tracking.repository.InMemoryCurrentStateStore;
import com.sfaas3.team3.tracking.repository.InMemoryDuplicateFilter;
import com.sfaas3.team3.tracking.repository.JdbcTrackingRepository;
import com.sfaas3.team3.tracking.repository.TrackingRepository;
import com.sfaas3.team3.tracking.service.BrokerDropWatcher;
import com.sfaas3.team3.tracking.service.CurrentStateStore;
import com.sfaas3.team3.tracking.service.DuplicateFilter;
import com.sfaas3.team3.tracking.service.IngestStats;
import com.sfaas3.team3.tracking.service.MasterDataProvider;
import com.sfaas3.team3.tracking.service.RealtimeTrackingListener;
import com.sfaas3.team3.tracking.service.TrackingQueryService;
import com.sfaas3.team3.tracking.service.TrackingListener;
import com.sfaas3.team3.tracking.service.ResyncRequestService;
import com.sfaas3.team3.tracking.service.StateChangeBuffer;
import com.sfaas3.team3.tracking.service.StateFlusher;
import com.sfaas3.team3.tracking.service.StateWriteMode;
import com.sfaas3.team3.tracking.service.TrackingService;
import java.time.Clock;
import java.time.Duration;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * 수집·실적(M8) 빈 조립. 모두 생성자 주입이다 (AGENTS.md §5).
 * 기준정보(MasterDataProvider)는 M7의 MasterDataTrackingProvider 빈을 쓴다. 임시 JSON 빈은 지웠다 (decision D-055).
 * ontrack.tracking.enabled=false면 만들지 않는다: DB·브로커 없이 뜨는 테스트(T3-6 API 테스트)를 위해서다 (decision D-045).
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "ontrack.tracking", name = "enabled", havingValue = "true", matchIfMissing = true)
public class TrackingConfig {

    /**
     * 상태 저장 방식 (#29, D36). immediate(기본) | batch. 다른 값이면 예외로 앱이 시작하지 않는다.
     * 기본값은 여기와 application.yml 두 곳에 있다(yml 없이 뜨는 테스트용)
     */
    @Bean
    StateWriteMode stateWriteMode(@Value("${ontrack.tracking.state-write-mode:immediate}") String value) {
        return StateWriteMode.fromConfig(value);
    }

    @Bean
    TrackingRepository trackingRepository(JdbcTemplate jdbcTemplate) {
        return new JdbcTrackingRepository(jdbcTemplate);
    }

    /** 현재 상태 저장소. 지금은 메모리, OnTrack을 여러 대 띄우면 Redis 구현으로 이 빈만 바꾼다 (decision D-049) */
    @Bean
    CurrentStateStore currentStateStore() {
        return new InMemoryCurrentStateStore();
    }

    /** 중복 확인. 지금은 메모리, 여러 대면 Redis(SET NX EX)로 이 빈만 바꾼다 (decision D-049) */
    @Bean
    DuplicateFilter duplicateFilter(Clock trackingClock) {
        return new InMemoryDuplicateFilter(trackingClock);
    }

    /** M8 시각. 테스트가 바꿀 수 있게 빈으로 둔다 */
    @Bean
    Clock trackingClock() {
        return Clock.systemUTC();
    }

    /**
     * Spring이 이 빈을 프록시로 감싸 TrackingService의 @Transactional이 동작한다.
     * 알림 받는 쪽(TrackingListener)은 4단계 WebSocket, M9 경보가 빈으로 더한다. 없으면 빈 목록.
     */
    @Bean
    TrackingService trackingService(MasterDataProvider masterDataProvider, TrackingRepository trackingRepository,
                                    ObjectProvider<TrackingListener> listeners, CurrentStateStore currentStateStore,
                                    DuplicateFilter duplicateFilter, Clock trackingClock,
                                    StateWriteMode stateWriteMode,
                                    @Value("${ontrack.tracking.state-flush-event-queue-max:10000}")
                                    int stateFlushEventQueueMax) {
        if (stateWriteMode == StateWriteMode.BATCH) {
            // batch 일 때만 바뀜 표시 버퍼를 만든다. 상한이 1 미만이면 StateChangeBuffer 가 거부해 시작 실패
            return new TrackingService(masterDataProvider.load(), trackingClock, trackingRepository,
                    listeners.orderedStream().toList(), currentStateStore, duplicateFilter, StateWriteMode.BATCH,
                    new StateChangeBuffer(stateFlushEventQueueMax));
        }
        return new TrackingService(masterDataProvider.load(), trackingClock, trackingRepository,
                listeners.orderedStream().toList(), currentStateStore, duplicateFilter); // immediate: 지금까지와 같다
    }

    /** 조회 REST와 WebSocket이 같이 쓰는 DTO 변환 (docs/api/tracking.md) */
    @Bean
    TrackingQueryService trackingQueryService(TrackingService trackingService) {
        return new TrackingQueryService(trackingService);
    }

    /**
     * 상태 변화를 화면으로 보내는 알림 받는 쪽 (decision D-050). TrackingService가 생성될 때 위 listeners로 들어간다.
     * 조회 서비스는 ObjectProvider로 나중에 꺼낸다: 바로 받으면 TrackingService ↔ 리스너 순환 참조가 된다.
     */
    @Bean
    RealtimeTrackingListener realtimeTrackingListener(ObjectProvider<TrackingQueryService> trackingQueryService,
                                                      RealtimePublisher realtimePublisher, Clock trackingClock) {
        return new RealtimeTrackingListener(trackingQueryService::getObject, realtimePublisher, trackingClock);
    }

    @Bean
    MqttSettings mqttSettings(@Value("${ontrack.mqtt.url}") String url,
                              @Value("${ontrack.mqtt.client-id}") String clientId,
                              @Value("${ontrack.mqtt.qos}") int qos,
                              @Value("${ontrack.mqtt.snapshot-qos:0}") int snapshotQos) {
        return new MqttSettings(url, clientId, qos, snapshotQos, TrackingRunner.SNAPSHOT_TOPICS);
    }

    @Bean
    MessageSubscriber messageSubscriber(MqttSettings mqttSettings) {
        return new PahoMessageSubscriber(mqttSettings);
    }

    /** 켜질 때 FMS 에 재동기화 요청(T3-73). 발행은 계획 발행용 MessagePublisher 를 같이 쓴다 */
    @Bean
    ResyncRequestService resyncRequestService(TrackingRepository trackingRepository,
                                              MessagePublisher planMessagePublisher, Clock trackingClock) {
        return new ResyncRequestService(trackingRepository, planMessagePublisher, trackingClock);
    }

    /**
     * 브로커가 버린 메시지 수 감시(#7, D23). 처리용과 다른 연결·client id, cleanSession=true, QoS 0.
     * 구독자를 MessageSubscriber 빈으로 내놓지 않는다: 처리용 구독자 주입(타입으로 찾음)이 모호해지지 않게.
     * start 는 실패해도 예외를 내지 않는다(메시지 처리에 영향 없음)
     */
    @Bean(initMethod = "start", destroyMethod = "stop")
    BrokerDropWatcher brokerDropWatcher(@Value("${ontrack.mqtt.url}") String url,
                                        @Value("${ontrack.tracking.broker-watch.enabled:true}") boolean enabled,
                                        @Value("${ontrack.tracking.broker-watch.client-id:ontrack-sys-1}")
                                        String clientId) {
        if (!enabled) {
            return BrokerDropWatcher.disabled();
        }
        return new BrokerDropWatcher(new PahoMessageSubscriber(new MqttSettings(url, clientId, 0), true));
    }

    @Bean
    TrackingRunner trackingRunner(TrackingService trackingService, MessageSubscriber messageSubscriber,
                                  ResyncRequestService resyncRequestService, BrokerDropWatcher brokerDropWatcher,
                                  // 요약 로그 주기(#5, D18). 0 = 끔, 음수 = TrackingRunner 가 거부해 시작 실패
                                  @Value("${ontrack.tracking.stats-log-interval:10s}")
                                  java.time.Duration statsLogInterval,
                                  StateWriteMode stateWriteMode, TrackingRepository trackingRepository,
                                  ObjectProvider<PlatformTransactionManager> transactionManager, Clock trackingClock,
                                  // 묶음 저장 주기(D2). batch 에서만 쓴다. 0 이하면 TrackingRunner 가 거부해 시작 실패
                                  @Value("${ontrack.tracking.state-flush-interval:1s}") Duration stateFlushInterval,
                                  // 저장 실패 WARN·한 행 실패 ERROR 간격(D35). 1 미만이면 StateFlusher 가 거부
                                  @Value("${ontrack.tracking.state-flush-warn-every:30}") int stateFlushWarnEvery) {
        // batch 일 때만 저장기를 만든다. 트랜잭션은 저장기가 TransactionTemplate 으로 직접 연다(D34)
        StateFlusher flusher = stateWriteMode == StateWriteMode.BATCH
                ? new StateFlusher(trackingService, trackingRepository, transactionManager.getObject(), trackingClock,
                        stateFlushWarnEvery)
                : null;
        return new TrackingRunner(trackingService, messageSubscriber, resyncRequestService,
                java.time.Duration.ofSeconds(2), 30, // 발행 클라이언트가 붙을 때까지 2초마다, 최대 1분
                new IngestStats(trackingService::rejectedCount, trackingService.stateLatency(), brokerDropWatcher,
                        stateWriteMode, flusher == null ? null : flusher::stats),
                statsLogInterval, flusher, stateFlushInterval);
    }
}
