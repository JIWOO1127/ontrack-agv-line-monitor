package com.sfaas3.team3.user.repository;

import com.sfaas3.team3.user.domain.Role;
import com.sfaas3.team3.user.domain.User;
import java.util.List;
import java.util.Optional;

/**
 * users 테이블 접근. 컬럼 계약은 docs/design/users-schema.md(제안).
 * 인터페이스로 둔 이유: Service 테스트에서 DB 없이 가짜 구현으로 바꾸기 위해서 (AGENTS.md §5).
 */
public interface UserRepository {

    Optional<User> findByEmployeeNo(String employeeNo);

    long countByRole(Role role);

    /** 해당 역할의 계정을 사번 오름차순으로 offset부터 limit개. 목록에 필요한 컬럼만 읽는다. */
    List<UserSummary> findSummariesByRole(Role role, int limit, long offset);

    /** 같은 사번이 이미 있으면 아무것도 바꾸지 않고 빈 값을 돌려준다(ON CONFLICT DO NOTHING). */
    Optional<User> insertIfAbsent(NewUser newUser);

    void updateLastLoginAt(long id);

    /** role이 OPERATOR인 행만 바꾼다. 대상이 없거나 ADMIN이면 빈 값. */
    Optional<User> updateActiveOfOperator(long id, boolean active, long updatedBy);
}
