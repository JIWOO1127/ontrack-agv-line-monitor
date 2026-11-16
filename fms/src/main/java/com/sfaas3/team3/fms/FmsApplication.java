package com.sfaas3.team3.fms;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * AGV 배차 서버(FMS). OnTrack 과 별개의 Spring Boot 앱(ADR-0006).
 *
 * <p>조립은 `mqtt/adapter/FmsConfiguration` → `FmsRuntime`(기준정보 로드 → 핸들러 → MQTT → tick)이 한다.
 */
@SpringBootApplication
public class FmsApplication {
    public static void main(String[] args) {
        SpringApplication.run(FmsApplication.class, args);
    }
}
