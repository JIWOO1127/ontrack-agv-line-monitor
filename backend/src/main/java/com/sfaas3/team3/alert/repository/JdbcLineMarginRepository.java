package com.sfaas3.team3.alert.repository;

import com.sfaas3.team3.alert.domain.AlertLevel;
import com.sfaas3.team3.alert.domain.LineMarginSample;
import com.sfaas3.team3.alert.domain.LineStopCause;
import com.sfaas3.team3.alert.domain.MarginState;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/**
 * 여유시간 이력 저장소 (V10__create_line_margin_sample.sql, T3-100). SQL은 파라미터 바인딩만 쓴다 (AGENTS.md §6).
 * 5초 칸 시작 시각(at)이 자연키라 같은 칸을 다시 저장해도 1행이다(ON CONFLICT DO NOTHING).
 */
public class JdbcLineMarginRepository implements LineMarginRepository {

    private static final RowMapper<LineMarginSample> MAPPER = JdbcLineMarginRepository::map;

    private final JdbcTemplate jdbc;

    public JdbcLineMarginRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void insert(LineMarginSample s) {
        // 재시작해서 같은 5초 칸에 다시 와도 처음 값을 남긴다 (같은 데이터가 두 번 와도 결과가 같게)
        jdbc.update("""
                INSERT INTO line_margin_sample (at, margin_s, margin_state, level, primary_cause,
                                                t_full_s, t_clear_s, eta_agv_s, eta_cell_s, bf_occupied)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (at) DO NOTHING
                """, s.at().atOffset(ZoneOffset.UTC), s.marginS(), s.marginState().name(), name(s.level()),
                name(s.primaryCause()), s.tFullS(), s.tClearS(), s.etaAgvS(), s.etaCellS(), s.bfOccupied());
    }

    @Override
    public List<LineMarginSample> findBetween(Instant from, Instant to) {
        // uq_line_margin_sample_at 인덱스로 범위를 읽는다. from 포함, to 제외
        return jdbc.query("""
                SELECT at, margin_s, margin_state, level, primary_cause, t_full_s, t_clear_s, eta_agv_s, eta_cell_s,
                       bf_occupied
                FROM line_margin_sample
                WHERE at >= ? AND at < ?
                ORDER BY at
                """, MAPPER, from.atOffset(ZoneOffset.UTC), to.atOffset(ZoneOffset.UTC));
    }

    private static LineMarginSample map(ResultSet rs, int row) throws SQLException {
        String level = rs.getString("level");
        String cause = rs.getString("primary_cause");
        return new LineMarginSample(rs.getObject("at", OffsetDateTime.class).toInstant(),
                rs.getObject("margin_s", Integer.class), MarginState.valueOf(rs.getString("margin_state")),
                level == null ? null : AlertLevel.valueOf(level), cause == null ? null : LineStopCause.valueOf(cause),
                rs.getObject("t_full_s", Integer.class), rs.getObject("t_clear_s", Integer.class),
                rs.getObject("eta_agv_s", Integer.class), rs.getObject("eta_cell_s", Integer.class),
                rs.getInt("bf_occupied"));
    }

    private static String name(Enum<?> value) {
        return value == null ? null : value.name();
    }
}
