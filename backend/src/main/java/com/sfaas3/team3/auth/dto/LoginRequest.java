package com.sfaas3.team3.auth.dto;

import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;
import com.sfaas3.team3.user.domain.EmployeeNumber;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

/**
 * POST /api/auth/login 요청. 비밀번호 규칙(영문+숫자)은 여기서 검사하지 않는다:
 * 규칙에 안 맞는 비밀번호도 "사번 또는 비밀번호가 올바르지 않습니다"로 똑같이 실패시키기 위해서.
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record LoginRequest(
        @NotBlank(message = "사번을 입력하세요.")
        @Pattern(regexp = EmployeeNumber.REGEX, message = "사번은 8자리 숫자여야 합니다.")
        String employeeNo,

        @NotBlank(message = "비밀번호를 입력하세요.")
        String password) {

    /** 로그에 찍혀도 비밀번호가 나가지 않게 한다. */
    @Override
    public String toString() {
        return "LoginRequest[employeeNo=" + EmployeeNumber.mask(employeeNo) + ", password=****]";
    }
}
