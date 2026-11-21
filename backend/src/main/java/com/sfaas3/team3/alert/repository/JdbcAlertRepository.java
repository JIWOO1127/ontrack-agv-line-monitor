package com.sfaas3.team3.alert.repository;

import com.sfaas3.team3.alert.domain.Alert;
import com.sfaas3.team3.alert.domain.AlertEventType;
import com.sfaas3.team3.alert.domain.AlertLevel;
import com.sfaas3.team3.alert.domain.AlertNote;
import com.sfaas3.team3.alert.domain.AlertStatus;
import com.sfaas3.team3.alert.domain.AlertType;
import com.sfaas3.team3.alert.domain.LineStopCause;
import com.sfaas3.team3.alert.domain.MarginCalc;
import com.sfaas3.team3.alert.domain.TargetKind;
import com.sfaas3.team3.alert.domain.WorstMoment;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * 경보 저장소 (V3__create_alert.sql). SQL은 파라미터 바인딩만 쓴다 (AGENTS.md §6).
 * 원인·조치·계산 값은 jsonb. 무한대(Double.POSITIVE_INFINITY)는 JSON에 없으므로 null로 저장하고 읽을 때 되돌린다.
 */
public class JdbcAlertRepository implements AlertRepository {

    private static final String COLUMNS = "id, type, target_kind, target, level, status, margin_s, calc::text AS calc, "
            + "causes::text AS causes, actions::text AS actions, opened_at, updated_at, acked_by, acked_at, cleared_at, "
            + "since_at"; // since_at: T3-75 마이그레이션(사람 반영) 필요
    private static final int RECENT_CLEARED = 50;
    private static final int CLEARED_LIMIT = 100;
    private static final TypeReference<List<AlertNote>> NOTES = new TypeReference<>() {
    };
    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {
    };

    private final JdbcTemplate jdbc;
    private final JsonMapper json;

    public JdbcAlertRepository(JdbcTemplate jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    public Alert save(Alert a, AlertEventType eventType, String actor) {
        long id = a.id() == null ? insert(a) : update(a);
        if (eventType != null) {
            // 같은 경보·같은 일·같은 시각은 한 번만 (재시도해도 이력이 늘지 않게)
            jdbc.update("""
                    INSERT INTO alert_event (alert_id, event_type, level, margin_s, actor, at)
                    VALUES (?, ?, ?, ?, ?, ?)
                    ON CONFLICT (alert_id, event_type, at) DO NOTHING
                    """, id, eventType.name(), a.level().name(), a.marginS(), actor, ts(a.updatedAt()));
        }
        return a.withId(id);
    }

    /** 자연키가 같으면 그 행을 갱신한다(ON CONFLICT). 어느 쪽이든 id를 돌려받는다 */
    private long insert(Alert a) {
        Long id = jdbc.queryForObject("""
                INSERT INTO alert (type, target_kind, target, level, status, margin_s, calc, causes, actions,
                                   opened_at, updated_at, acked_by, acked_at, cleared_at, since_at)
                VALUES (?, ?, ?, ?, ?, ?, ?::jsonb, ?::jsonb, ?::jsonb, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (type, target_kind, target, opened_at) DO UPDATE SET
                    level = EXCLUDED.level, status = EXCLUDED.status, margin_s = EXCLUDED.margin_s,
                    calc = EXCLUDED.calc, causes = EXCLUDED.causes, actions = EXCLUDED.actions,
                    updated_at = EXCLUDED.updated_at, acked_by = EXCLUDED.acked_by, acked_at = EXCLUDED.acked_at,
                    cleared_at = EXCLUDED.cleared_at
                RETURNING id
                """, Long.class, a.type().name(), a.targetKind().name(), a.target(), a.level().name(),
                a.status().name(), a.marginS(), calcJson(a.calc()), json.writeValueAsString(a.causes()),
                json.writeValueAsString(a.actions()), ts(a.openedAt()), ts(a.updatedAt()), a.ackedBy(),
                ts(a.ackedAt()), ts(a.clearedAt()), ts(a.sinceAt())); // since_at은 열 때만 쓰고 UPDATE하지 않는다
        return id;
    }

    private long update(Alert a) {
        jdbc.update("""
                UPDATE alert SET level = ?, status = ?, margin_s = ?, calc = ?::jsonb, causes = ?::jsonb,
                                 actions = ?::jsonb, updated_at = ?, acked_by = ?, acked_at = ?, cleared_at = ?
                WHERE id = ?
                """, a.level().name(), a.status().name(), a.marginS(), calcJson(a.calc()),
                json.writeValueAsString(a.causes()), json.writeValueAsString(a.actions()), ts(a.updatedAt()),
                a.ackedBy(), ts(a.ackedAt()), ts(a.clearedAt()), a.id());
        return a.id();
    }

    @Override
    public Optional<Alert> findById(long id) {
        return jdbc.query("SELECT " + COLUMNS + " FROM alert WHERE id = ?", mapper(), id).stream().findFirst();
    }

    @Override
    public List<Alert> findActive() {
        return jdbc.query("SELECT " + COLUMNS + " FROM alert WHERE status <> 'CLEARED' ORDER BY id", mapper());
    }

    @Override
    public List<Alert> findRecent(AlertStatus status) {
        if (status == null) {
            return jdbc.query("SELECT * FROM ("
                    + "SELECT " + COLUMNS + " FROM alert WHERE status <> 'CLEARED' "
                    + "UNION ALL (SELECT " + COLUMNS + " FROM alert WHERE status = 'CLEARED' "
                    + "ORDER BY cleared_at DESC LIMIT ?)) recent ORDER BY updated_at DESC, id DESC",
                    mapper(), RECENT_CLEARED);
        }
        int limit = status == AlertStatus.CLEARED ? CLEARED_LIMIT : Integer.MAX_VALUE;
        return jdbc.query("SELECT " + COLUMNS + " FROM alert WHERE status = ? ORDER BY updated_at DESC, id DESC "
                + "LIMIT ?", mapper(), status.name(), limit);
    }

    @Override
    public List<Alert> findLineStopRisksOpenedBetween(Instant from, Instant to) {
        // 원인 집계용 (T3-100). uq_alert (type, target_kind, target, opened_at) 인덱스의 앞부분을 쓴다
        return jdbc.query("SELECT " + COLUMNS + " FROM alert WHERE type = 'LINE_STOP_RISK' "
                + "AND opened_at >= ? AND opened_at < ? ORDER BY opened_at, id", mapper(), ts(from), ts(to));
    }

    // ---- 변환 ----

    private RowMapper<Alert> mapper() {
        return (rs, row) -> new Alert(
                rs.getLong("id"),
                AlertType.valueOf(rs.getString("type")),
                TargetKind.valueOf(rs.getString("target_kind")),
                rs.getString("target"),
                AlertLevel.valueOf(rs.getString("level")),
                AlertStatus.valueOf(rs.getString("status")),
                rs.getObject("margin_s", Integer.class),
                calc(rs.getString("calc")),
                json.readValue(rs.getString("causes"), NOTES),
                json.readValue(rs.getString("actions"), NOTES),
                instant(rs, "opened_at"),
                instant(rs, "updated_at"),
                rs.getString("acked_by"),
                instant(rs, "acked_at"),
                instant(rs, "cleared_at"),
                instant(rs, "since_at"));
    }

    private String calcJson(MarginCalc c) {
        if (c == null) {
            return null;
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("bf_occupied", c.bfOccupied());
        m.put("bf_capacity", c.bfCapacity());
        m.put("takt", finite(c.takt()));
        m.put("t_next", finite(c.tNext()));
        m.put("t_full", finite(c.tFull()));
        m.put("t_clear", finite(c.tClear()));
        m.put("eta_agv", finite(c.etaAgv()));
        m.put("eta_cell", finite(c.etaCell()));
        m.put("agv_unknown", c.agvUnknown()); // UNKNOWN 판정 복원용 (T3-87 4번). jsonb라 마이그레이션 없음
        m.put("cell_unknown", c.cellUnknown()); // 셀 쪽 모름 (T3-93 결품 공급 ETA 무효). jsonb라 마이그레이션 없음
        m.put("primary_cause", c.primaryCause() == null ? null : c.primaryCause().name()); // 결정 원인 (T3-100)
        m.put("worst", worstMap(c.worst())); // 가장 위험했던 순간 (T3-100). jsonb라 마이그레이션 없음
        return json.writeValueAsString(m);
    }

    /** worst → {margin_s(비움 불가 null), primary_cause, causes, at(ISO-8601 UTC)}. 없으면 null */
    private static Map<String, Object> worstMap(WorstMoment w) {
        if (w == null) {
            return null;
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("margin_s", w.marginS());
        m.put("primary_cause", w.primaryCause() == null ? null : w.primaryCause().name());
        m.put("causes", w.causes());
        m.put("at", w.at().toString());
        return m;
    }

    @SuppressWarnings("unchecked")
    private WorstMoment worst(Object value) {
        if (!(value instanceof Map<?, ?> raw)) {
            return null; // T3-100 전 행·아직 없음
        }
        Map<String, Object> m = (Map<String, Object>) raw;
        Object margin = m.get("margin_s");
        List<AlertNote> causes = json.convertValue(m.get("causes"), NOTES);
        return new WorstMoment(margin == null ? null : ((Number) margin).intValue(), cause(m.get("primary_cause")),
                causes == null ? List.of() : causes, Instant.parse(m.get("at").toString()));
    }

    private MarginCalc calc(String text) {
        if (text == null) {
            return null;
        }
        Map<String, Object> m = json.readValue(text, MAP);
        return new MarginCalc(((Number) m.get("bf_occupied")).intValue(), ((Number) m.get("bf_capacity")).intValue(),
                num(m, "takt"), num(m, "t_next"), num(m, "t_full"), num(m, "t_clear"), num(m, "eta_agv"),
                num(m, "eta_cell"), Boolean.TRUE.equals(m.get("agv_unknown")), // 예전 행은 키가 없어 false
                Boolean.TRUE.equals(m.get("cell_unknown")),
                cause(m.get("primary_cause")), // T3-100 전 행은 키가 없어 null
                worst(m.get("worst")));
    }

    /** 결정 원인 문자열 → enum. 없거나 null이면 null */
    private static LineStopCause cause(Object value) {
        return value == null ? null : LineStopCause.valueOf(value.toString());
    }

    /** 무한대는 JSON에 쓸 수 없어 null */
    private static Double finite(double v) {
        return Double.isInfinite(v) ? null : v;
    }

    private static double num(Map<String, Object> m, String key) {
        Object v = m.get(key);
        return v == null ? Double.POSITIVE_INFINITY : ((Number) v).doubleValue();
    }

    /** Instant → timestamptz. PostgreSQL 드라이버는 OffsetDateTime을 timestamptz로 바인딩한다 (M8 저장소와 같음) */
    private static OffsetDateTime ts(Instant instant) {
        return instant == null ? null : instant.atOffset(ZoneOffset.UTC);
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime t = rs.getObject(column, OffsetDateTime.class);
        return t == null ? null : t.toInstant();
    }
}
