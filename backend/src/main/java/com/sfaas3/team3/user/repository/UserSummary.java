package com.sfaas3.team3.user.repository;

import java.time.OffsetDateTime;

/** 사용자 목록 한 줄(목록에 필요한 컬럼만). 비밀번호 해시·내부 id·역할은 읽지 않는다. lastLoginAt은 로그인 이력이 없으면 null. */
public record UserSummary(String employeeNo, String name, boolean active, OffsetDateTime createdAt,
        OffsetDateTime lastLoginAt) {
}
