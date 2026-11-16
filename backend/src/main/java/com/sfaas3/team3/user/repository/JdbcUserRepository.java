package com.sfaas3.team3.user.repository;

import com.sfaas3.team3.user.domain.Role;
import com.sfaas3.team3.user.domain.User;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

/**
 * users 테이블 JdbcTemplate 구현. 컬럼 계약은 docs/design/users-schema.md(제안, 아직 미반영).
 * SQL은 모두 파라미터 바인딩(?)만 쓴다 (AGENTS.md §6).
 */
@Repository
public class JdbcUserRepository implements UserRepository {

    private static final String COLUMNS = "id, employee_no, password_hash, name, role, active, "
            + "created_by, created_at, updated_by, updated_at, last_login_at";

    private static final RowMapper<User> USER_ROW_MAPPER = JdbcUserRepository::mapRow;

    private final JdbcTemplate jdbcTemplate;

    public JdbcUserRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public Optional<User> findByEmployeeNo(String employeeNo) {
        return jdbcTemplate.query("SELECT " + COLUMNS + " FROM users WHERE employee_no = ?",
                USER_ROW_MAPPER, employeeNo).stream().findFirst();
    }

    @Override
    public long countByRole(Role role) {
        Long count = jdbcTemplate.queryForObject("SELECT count(*) FROM users WHERE role = ?", Long.class, role.name());
        return count == null ? 0 : count;
    }

    @Override
    public List<UserSummary> findSummariesByRole(Role role, int limit, long offset) {
        // employee_no는 8자리 숫자 문자열이라 문자열 정렬 = 사번 순서. UNIQUE라 페이지 사이 순서가 흔들리지 않는다.
        return jdbcTemplate.query("SELECT employee_no, name, active, created_at, last_login_at FROM users "
                        + "WHERE role = ? ORDER BY employee_no LIMIT ? OFFSET ?",
                (rs, rowNum) -> new UserSummary(
                        rs.getString("employee_no"),
                        rs.getString("name"),
                        rs.getBoolean("active"),
                        rs.getObject("created_at", OffsetDateTime.class),
                        rs.getObject("last_login_at", OffsetDateTime.class)),
                role.name(), limit, offset);
    }

    @Override
    public Optional<User> insertIfAbsent(NewUser newUser) {
        // 같은 사번이 두 번 와도 행은 하나 (ON CONFLICT DO NOTHING → RETURNING 결과 없음).
        return jdbcTemplate.query("INSERT INTO users (employee_no, password_hash, name, role, active, created_by, "
                        + "updated_by) VALUES (?, ?, ?, ?, true, ?, ?) "
                        + "ON CONFLICT (employee_no) DO NOTHING RETURNING " + COLUMNS,
                USER_ROW_MAPPER,
                newUser.employeeNo(), newUser.passwordHash(), newUser.name(), newUser.role().name(),
                newUser.createdBy(), newUser.createdBy()).stream().findFirst();
    }

    @Override
    public void updateLastLoginAt(long id) {
        jdbcTemplate.update("UPDATE users SET last_login_at = now() WHERE id = ?", id);
    }

    @Override
    public Optional<User> updateActiveOfOperator(long id, boolean active, long updatedBy) {
        return jdbcTemplate.query("UPDATE users SET active = ?, updated_by = ?, updated_at = now() "
                        + "WHERE id = ? AND role = ? RETURNING " + COLUMNS,
                USER_ROW_MAPPER, active, updatedBy, id, Role.OPERATOR.name()).stream().findFirst();
    }

    private static User mapRow(ResultSet rs, int rowNum) throws SQLException {
        return new User(
                rs.getLong("id"),
                rs.getString("employee_no"),
                rs.getString("password_hash"),
                rs.getString("name"),
                Role.valueOf(rs.getString("role")),
                rs.getBoolean("active"),
                rs.getObject("created_by", Long.class),
                rs.getObject("created_at", OffsetDateTime.class),
                rs.getObject("updated_by", Long.class),
                rs.getObject("updated_at", OffsetDateTime.class),
                rs.getObject("last_login_at", OffsetDateTime.class));
    }
}
