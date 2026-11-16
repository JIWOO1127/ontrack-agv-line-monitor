package com.sfaas3.team3.user.domain;

import java.time.OffsetDateTime;

/**
 * 사용자 (users 테이블 한 행). JPA를 쓰지 않으므로 @Entity가 없는 record다.
 * API 응답으로 직접 내보내지 않는다(각 기능의 응답 DTO로 바꾼다).
 * createdBy·updatedBy는 만든·바꾼 ADMIN의 id. bootstrap으로 만든 ADMIN은 null.
 */
public record User(
        Long id,
        String employeeNo,
        String passwordHash,
        String name,
        Role role,
        boolean active,
        Long createdBy,
        OffsetDateTime createdAt,
        Long updatedBy,
        OffsetDateTime updatedAt,
        OffsetDateTime lastLoginAt) {

    public boolean isAdmin() {
        return role == Role.ADMIN;
    }

    /** 로그에 찍혀도 비밀번호 해시와 사번 전체가 나가지 않게 한다. */
    @Override
    public String toString() {
        return "User[id=" + id + ", employeeNo=" + EmployeeNumber.mask(employeeNo)
                + ", role=" + role + ", active=" + active + "]";
    }
}
