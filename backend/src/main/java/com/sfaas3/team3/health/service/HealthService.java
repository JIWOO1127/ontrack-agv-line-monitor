package com.sfaas3.team3.health.service;

import com.sfaas3.team3.health.domain.HealthStatus;
import com.sfaas3.team3.health.repository.DbClock;
import org.springframework.stereotype.Service;

/**
 * 앱·DB 상태를 판단한다. HTTP 상태 코드는 Controller가 정한다.
 * @Transactional을 붙이지 않는다: 트랜잭션 시작(커넥션 획득) 단계에서 DB 실패가 나면
 * 아래 catch에 닿기 전에 예외가 나서 DOWN 판단을 할 수 없다.
 */
@Service
public class HealthService {

    private final DbClock dbClock;

    public HealthService(DbClock dbClock) {
        this.dbClock = dbClock;
    }

    public HealthStatus check() {
        try {
            return HealthStatus.dbUp(dbClock.now());
        } catch (RuntimeException e) {
            // DB가 없어도 앱은 떠 있음을 알려 준다 (기존 동작과 같다).
            return HealthStatus.dbDown();
        }
    }
}
