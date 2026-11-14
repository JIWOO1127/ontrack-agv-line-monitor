package com.sfaas3.team3.health.controller;

import com.sfaas3.team3.health.domain.HealthStatus;
import com.sfaas3.team3.health.dto.HealthResponse;
import com.sfaas3.team3.health.service.HealthService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 뼈대 확인용 API 하나. 화면 → API → DB 연결이 끝까지 되는지 본다.
 * 상태 판단은 HealthService가 하고, 여기서는 HTTP 상태 코드와 응답 DTO만 정한다.
 */
@RestController
@RequestMapping("/api/health")
public class HealthController {

    private final HealthService healthService;

    public HealthController(HealthService healthService) {
        this.healthService = healthService;
    }

    @GetMapping
    public ResponseEntity<HealthResponse> health() {
        HealthStatus result = healthService.check();
        // DB DOWN은 503으로 "DB 문제"를 구분한다.
        HttpStatus httpStatus = result.isDbUp() ? HttpStatus.OK : HttpStatus.SERVICE_UNAVAILABLE;
        return ResponseEntity.status(httpStatus).body(HealthResponse.from(result));
    }
}
