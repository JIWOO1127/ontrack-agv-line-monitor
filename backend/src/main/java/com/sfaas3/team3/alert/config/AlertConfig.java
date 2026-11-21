package com.sfaas3.team3.alert.config;

import com.sfaas3.team3.alert.domain.AlertSettings;
import com.sfaas3.team3.alert.repository.AlertRepository;
import com.sfaas3.team3.alert.repository.JdbcAlertRepository;
import com.sfaas3.team3.alert.repository.JdbcLineMarginRepository;
import com.sfaas3.team3.alert.repository.LineMarginRepository;
import com.sfaas3.team3.alert.repository.MasterDataAlertProvider;
import com.sfaas3.team3.alert.service.AlertMasterDataReloader;
import com.sfaas3.team3.alert.service.AlertService;
import com.sfaas3.team3.alert.service.AlertTrackingListener;
import com.sfaas3.team3.alert.service.AlertWorker;
import com.sfaas3.team3.alert.service.KitStockSource;
import com.sfaas3.team3.alert.service.LineMarginService;
import com.sfaas3.team3.alert.service.LineStopCauseService;
import com.sfaas3.team3.common.realtime.RealtimePublisher;
import com.sfaas3.team3.masterdata.service.MasterDataQueryService;
import com.sfaas3.team3.tracking.service.CurrentStateStore;
import com.sfaas3.team3.tracking.service.TrackingService;
import java.time.Clock;
import java.time.Duration;
import java.util.Set;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * 경보·정지 권고(M9) 빈 조립. 생성자 주입만 쓴다 (AGENTS.md §5).
 * M8이 켜져 있고 ontrack.alert.enabled일 때만 만든다(M8의 현재 상태 저장소·알림 통로가 필요). 테스트 기본값은 꺼짐.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnExpression("${ontrack.tracking.enabled:true} and ${ontrack.alert.enabled:true}")
@EnableConfigurationProperties(AlertProperties.class)
public class AlertConfig {

    @Bean
    MasterDataAlertProvider masterDataAlertProvider(MasterDataQueryService query, AlertProperties properties) {
        return new MasterDataAlertProvider(query, Duration.ofSeconds(properties.clearHoldSeconds()),
                Set.copyOf(properties.inverterEquipmentIds()));
    }

    /** 기준값은 시작할 때 한 번 읽는다. 필요한 행이 없으면 여기서 시작이 멈춘다 */
    @Bean
    AlertSettings alertSettings(MasterDataAlertProvider provider) {
        return provider.settings();
    }

    @Bean
    AlertRepository alertRepository(JdbcTemplate jdbcTemplate, JsonMapper jsonMapper) {
        return new JdbcAlertRepository(jdbcTemplate, jsonMapper);
    }

    @Bean
    LineMarginRepository lineMarginRepository(JdbcTemplate jdbcTemplate) {
        return new JdbcLineMarginRepository(jdbcTemplate);
    }

    /** 여유시간 이력 (T3-100). 저장 스레드 하나 + 1시간 분량 대기열. 앱이 멈출 때 close()로 스레드를 정리한다 */
    @Bean
    LineMarginService lineMarginService(LineMarginRepository lineMarginRepository) {
        return LineMarginService.create(lineMarginRepository, LineMarginService.DEFAULT_QUEUE_CAPACITY);
    }

    /** 정지 위험 원인별 집계 (T3-100). 열린 경보의 지속 시간은 판정과 같은 시계로 센다 */
    @Bean
    LineStopCauseService lineStopCauseService(AlertRepository alertRepository, Clock trackingClock) {
        return new LineStopCauseService(alertRepository, trackingClock);
    }

    /**
     * Spring이 프록시로 감싸 @Transactional이 동작한다.
     * 셀 키트 재고(T3-93)는 TrackingService를 ObjectProvider로 판정 때 꺼낸다: 바로 받으면
     * TrackingService → 리스너(AlertTrackingListener) → AlertService → TrackingService 순환 참조가 된다.
     */
    @Bean
    AlertService alertService(AlertRepository alertRepository, RealtimePublisher realtimePublisher,
                              CurrentStateStore currentStateStore, AlertSettings alertSettings,
                              MasterDataAlertProvider provider, Clock trackingClock,
                              ObjectProvider<TrackingService> trackingService, LineMarginService lineMarginService) {
        KitStockSource kitStocks = (zone, kit) -> trackingService.getObject().reportedKitStock(zone, kit);
        return AlertService.create(alertRepository, realtimePublisher, currentStateStore, alertSettings,
                provider.master(), trackingClock, kitStocks, lineMarginService);
    }

    @Bean
    AlertWorker alertWorker() {
        return new AlertWorker();
    }

    @Bean
    AlertRunner alertRunner(AlertService alertService, AlertWorker alertWorker, AlertSettings alertSettings) {
        return new AlertRunner(alertService, alertWorker, alertSettings);
    }

    /** 기준정보 반영(커밋 후) → 판정 스레드에서 기준값·기준정보를 다시 읽는다 (T3-24) */
    @Bean
    AlertMasterDataReloader alertMasterDataReloader(MasterDataAlertProvider provider, AlertService alertService,
                                                    AlertWorker alertWorker, AlertSettings alertSettings) {
        return new AlertMasterDataReloader(provider, alertService, alertWorker::submit, alertSettings);
    }

    /** M8 알림 통로에 붙는다. TrackingService가 생성될 때 listeners로 들어간다 */
    @Bean
    AlertTrackingListener alertTrackingListener(AlertWorker alertWorker, AlertService alertService) {
        return new AlertTrackingListener(alertWorker::submit, alertService);
    }
}
