package com.sfaas3.team3.plan.repository;

import com.sfaas3.team3.plan.domain.PlanLine;
import com.sfaas3.team3.plan.domain.PlanStatus;
import com.sfaas3.team3.plan.domain.Priority;
import com.sfaas3.team3.plan.domain.StoredPlan;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * PostgreSQL 구현. SQL은 파라미터 바인딩만 쓴다(AGENTS.md §6).
 * 중복은 조회 후 삽입이 아니라 INSERT ... ON CONFLICT DO NOTHING으로 막는다. 같은 키를 넣는 다른 트랜잭션이 아직
 * 끝나지 않았으면 PostgreSQL이 그 트랜잭션이 끝날 때까지 기다렸다가 판단하므로, 동시에 와도 한 건만 들어간다.
 */
@Repository
public class JdbcPlanRepository implements PlanRepository {

    /** 충돌 대상을 적지 않아 UNIQUE(plan_id)·UNIQUE(file_hash) 둘 다에 적용된다 */
    private static final String INSERT_PLAN =
            "INSERT INTO production_plan (plan_id, file_hash, created_by) VALUES (?, ?, ?) "
                    + "ON CONFLICT DO NOTHING RETURNING id";

    private static final String INSERT_ROW =
            "INSERT INTO production_plan_item (plan_id, row_no, seq, spec, qty, planned_start, priority, note) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?)";

    /** 행 수·qty 합계는 계획 행에서 센다 */
    private static final String SELECT_PLAN =
            "SELECT p.id, p.plan_id, p.version, p.status, p.file_hash, p.created_at, p.released_at, "
                    + "count(i.id) AS row_count, coalesce(sum(i.qty), 0) AS total_qty "
                    + "FROM production_plan p LEFT JOIN production_plan_item i ON i.plan_id = p.plan_id ";

    private static final String GROUP = " GROUP BY p.id";

    private static final String SELECT_ROWS =
            "SELECT row_no, seq, spec, qty, planned_start, priority, note FROM production_plan_item "
                    + "WHERE plan_id = ? ORDER BY seq";

    private final JdbcTemplate jdbc;

    public JdbcPlanRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public boolean hasPlanTables() {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT to_regclass('production_plan') IS NOT NULL "
                        + "AND to_regclass('production_plan_item') IS NOT NULL", Boolean.class));
    }

    @Override
    public Optional<Long> insertPlanIfAbsent(String planId, String fileHash, Long createdBy) {
        List<Long> ids = jdbc.query(INSERT_PLAN, (rs, i) -> rs.getLong(1), planId, fileHash, createdBy);
        return ids.stream().findFirst();
    }

    @Override
    public void insertRows(String planId, List<PlanLine> lines) {
        jdbc.batchUpdate(INSERT_ROW, lines, 200, (ps, l) -> {
            ps.setString(1, planId);
            ps.setInt(2, l.row());
            ps.setInt(3, l.seq());
            ps.setString(4, l.spec());
            ps.setInt(5, l.qty());
            if (l.plannedStart() == null) {
                ps.setNull(6, Types.TIME);
            } else {
                ps.setObject(6, l.plannedStart());
            }
            ps.setString(7, l.priority().name());
            ps.setString(8, l.note());
        });
    }

    @Override
    public boolean markReleased(String planId, Instant releasedAt) {
        return jdbc.update("UPDATE production_plan SET status = 'RELEASED', released_at = ? "
                + "WHERE plan_id = ? AND status = 'VALIDATED'", releasedAt.atOffset(ZoneOffset.UTC), planId) == 1;
    }

    @Override
    public Optional<StoredPlan> findByFileHash(String fileHash) {
        return first(jdbc.query(SELECT_PLAN + "WHERE p.file_hash = ?" + GROUP, JdbcPlanRepository::plan, fileHash));
    }

    @Override
    public Optional<StoredPlan> findByPlanId(String planId) {
        return first(jdbc.query(SELECT_PLAN + "WHERE p.plan_id = ?" + GROUP, JdbcPlanRepository::plan, planId));
    }

    @Override
    public List<PlanLine> findRows(String planId) {
        return jdbc.query(SELECT_ROWS, (rs, i) -> new PlanLine(rs.getInt("row_no"), rs.getInt("seq"),
                rs.getString("spec"), rs.getInt("qty"), rs.getObject("planned_start", LocalTime.class),
                Priority.valueOf(rs.getString("priority")), rs.getString("note")), planId);
    }

    @Override
    public List<StoredPlan> findAll() {
        return jdbc.query(SELECT_PLAN + GROUP + " ORDER BY p.created_at DESC, p.id DESC", JdbcPlanRepository::plan);
    }

    private static Optional<StoredPlan> first(List<StoredPlan> plans) {
        return plans.stream().findFirst();
    }

    private static StoredPlan plan(ResultSet rs, int rowNum) throws SQLException {
        return new StoredPlan(rs.getLong("id"), rs.getString("plan_id"), rs.getInt("version"),
                PlanStatus.valueOf(rs.getString("status")), rs.getString("file_hash"), rs.getInt("row_count"),
                rs.getLong("total_qty"), instant(rs, "created_at"), instant(rs, "released_at"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime t = rs.getObject(column, OffsetDateTime.class);
        return t == null ? null : t.toInstant();
    }
}
