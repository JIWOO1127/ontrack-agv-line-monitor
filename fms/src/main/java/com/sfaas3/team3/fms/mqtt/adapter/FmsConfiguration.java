package com.sfaas3.team3.fms.mqtt.adapter;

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
 * {@code FMS_MQTT_CONNECT_ATTEMPTS}. 점유(T3-42)는 기본 꺼짐: {@code FMS_TRAFFIC_ENABLED}, {@code FMS_TRAFFIC_LOOKAHEAD_STEPS},
 * {@code FMS_TRAFFIC_REPORT_AFTER_SECONDS}. client_id 는 `프로그램-노트북번호` 형식(interface.md §1, 예: `fms-1`).
 */
@Configuration
public class FmsConfiguration {

    @Bean
    Clock fmsClock() {
        return Clock.systemUTC();
    }

    @Bean(initMethod = "start", destroyMethod = "stop")
    FmsRuntime fmsRuntime(Clock clock,
            @Value("${fms.mqtt.url:tcp://localhost:1883}") String mqttUrl,
            @Value("${fms.mqtt.client-id:fms-1}") String clientId,
            @Value("${fms.master-data-dir:master-data}") String masterDataDir,
            @Value("${fms.tick-ms:1000}") long tickMs,
            @Value("${fms.mqtt.connect-attempts:30}") int connectAttempts,
            @Value("${fms.traffic.enabled:false}") boolean trafficEnabled,
            @Value("${fms.traffic.lookahead-steps:2}") int trafficLookaheadSteps,
            @Value("${fms.traffic.report-after-seconds:3}") long trafficReportAfterSeconds) throws MqttException {
        return new FmsRuntime(new FmsRuntime.Config(mqttUrl, clientId, Path.of(masterDataDir),
                Duration.ofMillis(tickMs), connectAttempts), clock,
                new FmsRuntime.TrafficConfig(trafficEnabled, trafficLookaheadSteps,
                        Duration.ofSeconds(trafficReportAfterSeconds)));
    }
}
