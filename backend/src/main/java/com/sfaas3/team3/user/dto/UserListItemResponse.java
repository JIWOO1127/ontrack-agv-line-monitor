package com.sfaas3.team3.user.dto;

import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;
import com.sfaas3.team3.user.repository.UserSummary;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

/**
 * 사용자 목록 한 줄(JSON snake_case). 사번은 앞자리 0을 보존하는 문자열. 시각은 +09:00 ISO-8601.
 * lastLoginAt은 로그인 이력이 없으면 null. 내부 id, 역할, 비밀번호 해시는 넣지 않는다.
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record UserListItemResponse(String employeeNo, String name, boolean active, OffsetDateTime createdAt,
        OffsetDateTime lastLoginAt) {

    public static UserListItemResponse from(UserSummary summary) {
        return new UserListItemResponse(summary.employeeNo(), summary.name(), summary.active(),
                kst(summary.createdAt()), kst(summary.lastLoginAt()));
    }

    /** 계약 §1: 보낼 때 +09:00. 같은 시각을 오프셋만 바꿔 표현한다. */
    private static OffsetDateTime kst(OffsetDateTime time) {
        return time == null ? null : time.withOffsetSameInstant(KST);
    }

    private static final ZoneOffset KST = ZoneOffset.ofHours(9);
}
