package com.sfaas3.team3.user.dto;

import com.sfaas3.team3.user.repository.UserSummary;
import java.time.OffsetDateTime;

/**
 * 사용자 목록 한 줄. 사번은 앞자리 0을 보존하는 문자열. 시각은 오프셋 포함 ISO-8601(화면에서 KST로 바꾼다).
 * lastLoginAt은 로그인 이력이 없으면 null. 내부 id, 역할, 비밀번호 해시는 넣지 않는다.
 */
public record UserListItemResponse(String employeeNo, String name, boolean active, OffsetDateTime createdAt,
        OffsetDateTime lastLoginAt) {

    public static UserListItemResponse from(UserSummary summary) {
        return new UserListItemResponse(summary.employeeNo(), summary.name(), summary.active(), summary.createdAt(),
                summary.lastLoginAt());
    }
}
