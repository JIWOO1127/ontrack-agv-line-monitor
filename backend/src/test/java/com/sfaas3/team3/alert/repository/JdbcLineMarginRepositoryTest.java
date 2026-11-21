package com.sfaas3.team3.alert.repository;

import static com.sfaas3.team3.alert.support.AlertFixtures.T0;
import static com.sfaas3.team3.tracking.support.TrackingDb.count;
import static org.assertj.core.api.Assertions.assertThat;

import com.sfaas3.team3.alert.domain.AlertLevel;
import com.sfaas3.team3.alert.domain.LineMarginSample;
import com.sfaas3.team3.alert.domain.LineStopCause;
import com.sfaas3.team3.alert.domain.MarginState;
import com.sfaas3.team3.tracking.support.RequiresDocker;
import com.sfaas3.team3.tracking.support.TrackingDb;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** 여유시간 이력 저장 (V10__create_line_margin_sample.sql, T3-100). 실제 PostgreSQL 17 + 운영과 같은 Flyway 파일 */
@Testcontainers
@RequiresDocker
class JdbcLineMarginRepositoryTest {

    @Container
    static final PostgreSQLContainer PG = TrackingDb.container();

    private static JdbcTemplate jdbc;
    private JdbcLineMarginRepository repository;

    @BeforeAll
    static void migrate() {
        jdbc = TrackingDb.migrate(PG);
    }

    @BeforeEach
    void setUp() {
        jdbc.execute("TRUNCATE line_margin_sample RESTART IDENTITY");
        repository = new JdbcLineMarginRepository(jdbc);
    }

    private static LineMarginSample number(long second, int margin) {
        return new LineMarginSample(T0.plusSeconds(second), margin, MarginState.NUMBER, AlertLevel.WARNING,
                LineStopCause.CELL_FULL, 176, 120, 18, 120, 1);
    }

    @Test
    void 저장하면_그대로_읽힌다_시간대까지() {
        LineMarginSample s = number(5, 56);

        repository.insert(s);

        assertThat(repository.findBetween(T0, T0.plusSeconds(10))).containsExactly(s);
    }

    @Test
    void 같은_at을_두_번_저장해도_1행이고_처음_값이_남는다() {
        repository.insert(number(5, 56));
        repository.insert(number(5, -10)); // 재시작해서 같은 5초 칸에 다시 옴 → ON CONFLICT DO NOTHING

        assertThat(count(jdbc, "line_margin_sample")).isEqualTo(1);
        assertThat(repository.findBetween(T0, T0.plusSeconds(10))).extracting(LineMarginSample::marginS)
                .containsExactly(56);
    }

    @Test
    void 무한대는_NULL과_margin_state로_저장하고_열린_경보가_없으면_level은_NULL() {
        LineMarginSample cannotClear = new LineMarginSample(T0, null, MarginState.CANNOT_CLEAR, AlertLevel.CRITICAL,
                LineStopCause.AGV_SHORTAGE, 52, null, null, 0, 2);
        LineMarginSample noRisk = new LineMarginSample(T0.plusSeconds(5), null, MarginState.NO_RISK, null, null,
                null, 0, 0, 0, 0);

        repository.insert(cannotClear);
        repository.insert(noRisk);

        assertThat(repository.findBetween(T0, T0.plusSeconds(10))).containsExactly(cannotClear, noRisk);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM line_margin_sample WHERE margin_s IS NULL AND "
                + "t_clear_s IS NULL AND level = 'CRITICAL'", Integer.class)).isEqualTo(1);
    }

    @Test
    void 기간은_from_포함_to_제외이고_at_오름차순() {
        repository.insert(number(10, 3));
        repository.insert(number(0, 1));
        repository.insert(number(5, 2));
        repository.insert(number(15, 4));

        List<LineMarginSample> found = repository.findBetween(T0, T0.plusSeconds(15));

        assertThat(found).extracting(LineMarginSample::marginS).containsExactly(1, 2, 3);
    }

    @Test
    void 빈_기간이면_빈_목록() {
        repository.insert(number(0, 1));

        assertThat(repository.findBetween(T0.plusSeconds(60), T0.plusSeconds(120))).isEmpty();
    }
}
