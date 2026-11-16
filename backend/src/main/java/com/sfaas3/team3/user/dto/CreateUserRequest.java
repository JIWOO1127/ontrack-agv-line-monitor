package com.sfaas3.team3.user.dto;

import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;
import com.sfaas3.team3.user.domain.EmployeeNumber;
import com.sfaas3.team3.user.domain.PasswordPolicy;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * POST /api/users 요청(JSON은 snake_case: employee_no). role은 받지 않는다(항상 OPERATOR).
 * 요청에 role 같은 다른 필드가 와도 무시된다.
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record CreateUserRequest(
        @NotBlank(message = "사번을 입력하세요.")
        @Pattern(regexp = EmployeeNumber.REGEX, message = "사번은 8자리 숫자여야 합니다.")
        String employeeNo,

        @NotBlank(message = "이름을 입력하세요.")
        @Size(max = 50, message = "이름은 50자 이하여야 합니다.")
        String name,

        @NotBlank(message = "비밀번호를 입력하세요.")
        @Pattern(regexp = PasswordPolicy.REGEX, message = "비밀번호는 영문과 숫자를 각각 하나 이상 포함해야 합니다.")
        @Size(max = PasswordPolicy.MAX_BYTES, message = "비밀번호가 너무 깁니다.")
        String password) {

    /** 로그에 찍혀도 비밀번호가 나가지 않게 한다. */
    @Override
    public String toString() {
        return "CreateUserRequest[employeeNo=" + EmployeeNumber.mask(employeeNo) + ", password=****]";
    }
}
