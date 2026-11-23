package com.sfaas3.team3.fms.mqtt.adapter;

import com.sfaas3.team3.fms.journal.adapter.RedisStreamJournal;
import com.sfaas3.team3.fms.journal.domain.FmsJournal;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import org.eclipse.paho.client.mqttv3.MqttException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Spring 조립. 환경변수는 relaxed binding 으로 읽는다:
 * {@code FMS_MQTT_URL}, {@code FMS_MQTT_CLIENT_ID}, {@code FMS_MASTER_DATA_DIR}, {@code FMS_TICK_MS},
 * {@code FMS_MQTT_CONNECT_ATTEMPTS}. 점유(T3-42)는 기본 켜짐(T3-115): {@code FMS_TRAFFIC_ENABLED}, {@code FMS_TRAFFIC_LOOKAHEAD_STEPS},
 * {@code FMS_TRAFFIC_REPORT_AFTER_SECONDS}. 배차 기록 보관(T3-73)은 기본 켜짐(T3-115): {@code FMS_JOURNAL_ENABLED},
 * {@code FMS_JOURNAL_REDIS_URL}, {@code FMS_JOURNAL_RETENTION}. 2구간 선행 대기(T3-111)는 기본 켜짐(T3-115): {@code FMS_PRESTAGE_ENABLED},
 * {@code FMS_PRESTAGE_MARGIN_SECONDS}(20), {@code FMS_PRESTAGE_TIMEOUT_SECONDS}(60).
 * 점유는 단방향 순환로 지도(docs/design/master-data-loop, ADR-0023)를 전제로 한다. 옛 지도로 띄울 때는 FMS_TRAFFIC_ENABLED=false.
 * client_id 는 `프로그램-노트북번호` 형식(interface.md §1, 예: `fms-1`).
 */
@Configuration
public class FmsConfiguration {

    @Bean
    Clock fmsClock() {
        return Clock.systemUTC();
    }

    /** 배차 기록 보관(T3-73). 기본은 켜짐(T3-115). false 면 NOOP. 켜면 Redis Stream, 종료 때 연결을 닫는다(AutoCloseable). */
    @Bean
    FmsJournal fmsJournal(@Value("${fms.journal.enabled:true}") boolean enabled,
            @Value("${fms.journal.redis-url:redis://localhost:6379}") String redisUrl) {
        return journalFor(enabled, redisUrl);
    }

    static FmsJournal journalFor(boolean enabled, String redisUrl) {
        return enabled ? new RedisStreamJournal(redisUrl) : FmsJournal.NOOP;
    }

    @Bean(initMethod = "start", destroyMethod = "stop")
    FmsRuntime fmsRuntime(Clock clock, FmsJournal fmsJournal,
            @Value("${fms.journal.retention:24h}") Duration journalRetention,
            @Value("${fms.mqtt.url:tcp://localhost:1883}") String mqttUrl,
            @Value("${fms.mqtt.client-id:fms-1}") String clientId,
            @Value("${fms.master-data-dir:master-data}") String masterDataDir,
            @Value("${fms.tick-ms:1000}") long tickMs,
            @Value("${fms.mqtt.connect-attempts:30}") int connectAttempts,
            @Value("${fms.traffic.enabled:true}") boolean trafficEnabled,
            @Value("${fms.traffic.lookahead-steps:2}") int trafficLookaheadSteps,
            @Value("${fms.traffic.report-after-seconds:3}") long trafficReportAfterSeconds,
            // T3-111 2구간 선행 대기: FMS_PRESTAGE_ENABLED, FMS_PRESTAGE_MARGIN_SECONDS, FMS_PRESTAGE_TIMEOUT_SECONDS (기본 켜짐(T3-115)·20·60)
            @Value("${fms.prestage.enabled:true}") boolean preStageEnabled,
            @Value("${fms.prestage.margin-seconds:20}") long preStageMarginSeconds,
            @Value("${fms.prestage.timeout-seconds:60}") long preStageTimeoutSeconds) throws MqttException {
        return new FmsRuntime(new FmsRuntime.Config(mqttUrl, clientId, Path.of(masterDataDir),
                Duration.ofMillis(tickMs), connectAttempts), clock,
                new FmsRuntime.TrafficConfig(trafficEnabled, trafficLookaheadSteps,
                        Duration.ofSeconds(trafficReportAfterSeconds)),
                fmsJournal, journalRetention,
                new FmsRuntime.PreStageConfig(preStageEnabled, Duration.ofSeconds(preStageMarginSeconds),
                        Duration.ofSeconds(preStageTimeoutSeconds)));
    }
}
