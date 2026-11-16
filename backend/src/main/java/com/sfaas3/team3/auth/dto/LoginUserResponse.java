package com.sfaas3.team3.auth.dto;

import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;
import com.sfaas3.team3.auth.domain.LoginUser;

/** 로그인 성공·현재 사용자 응답. 내부 id와 비밀번호 관련 값은 넣지 않는다. */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record LoginUserResponse(String employeeNo, String name, String role) {

    public static LoginUserResponse from(LoginUser user) {
        return new LoginUserResponse(user.employeeNo(), user.name(), user.role().name());
    }
}
