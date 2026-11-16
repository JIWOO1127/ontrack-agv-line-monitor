package com.sfaas3.team3.user.dto;

import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;
import com.sfaas3.team3.user.domain.User;

/** 관리자 사용자 API 응답. 내부 id, createdBy·updatedBy, 비밀번호 해시는 넣지 않는다. */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record UserResponse(String employeeNo, String name, String role, boolean active) {

    public static UserResponse from(User user) {
        return new UserResponse(user.employeeNo(), user.name(), user.role().name(), user.active());
    }
}
