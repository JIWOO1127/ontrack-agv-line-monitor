package com.sfaas3.team3.health.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.sfaas3.team3.health.domain.HealthStatus;
import com.sfaas3.team3.health.repository.DbClock;
import java.time.OffsetDateTime;
import org.junit.jupiter.api.Test;

class HealthServiceTest {

    @Test
    void DB_조회가_성공하면_앱_UP_DB_UP과_DB_시각() {
        OffsetDateTime dbTime = OffsetDateTime.parse("2026-11-14T09:00:00+09:00");
        HealthService service = new HealthService(() -> dbTime);

        HealthStatus result = service.check();

        assertThat(result.application()).isEqualTo(HealthStatus.State.UP);
        assertThat(result.database()).isEqualTo(HealthStatus.State.UP);
        assertThat(result.dbTime()).isEqualTo(dbTime);
        assertThat(result.isDbUp()).isTrue();
    }

    @Test
    void DB_조회에서_예외가_나면_앱_UP_DB_DOWN_시각_없음() {
        DbClock broken = () -> {
            throw new IllegalStateException("db down");
        };
        HealthService service = new HealthService(broken);

        HealthStatus result = service.check();

        assertThat(result.application()).isEqualTo(HealthStatus.State.UP);
        assertThat(result.database()).isEqualTo(HealthStatus.State.DOWN);
        assertThat(result.dbTime()).isNull();
        assertThat(result.isDbUp()).isFalse();
    }

    @Test
    void 두_번_연속_호출해도_매번_DB를_다시_확인한다() {
        // 같은 요청이 두 번 와도 이전 결과를 캐시하지 않고 현재 DB 상태를 본다 (AGENTS.md §9).
        int[] calls = {0};
        HealthService service = new HealthService(() -> {
            calls[0]++;
            if (calls[0] == 2) {
                throw new IllegalStateException("db down");
            }
            return OffsetDateTime.parse("2026-11-14T09:00:00+09:00");
        });

        assertThat(service.check().isDbUp()).isTrue();
        assertThat(service.check().isDbUp()).isFalse();
        assertThat(calls[0]).isEqualTo(2);
    }
}
