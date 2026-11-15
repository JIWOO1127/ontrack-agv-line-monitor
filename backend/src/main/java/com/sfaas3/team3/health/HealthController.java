package com.sfaas3.team3.health;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 뼈대 확인용 API 하나. 화면 → API → DB 연결이 끝까지 되는지 본다.
 * 업무 기능이 아니므로 Service 계층 없이 둔다(예외).
 */
@RestController
@RequestMapping("/api/health")
public class HealthController {

    private final DbClock dbClock;

    public HealthController(DbClock dbClock) {
        this.dbClock = dbClock;
    }

    @GetMapping
    public ResponseEntity<HealthResponse> health() {
        try {
            return ResponseEntity.ok(new HealthResponse("UP", "UP", dbClock.now()));
        } catch (RuntimeException e) {
            // DB가 없어도 앱은 떠 있음을 알려 준다. 503으로 "DB 문제"를 구분한다.
            return ResponseEntity.status(503).body(new HealthResponse("UP", "DOWN", null));
        }
    }
}
