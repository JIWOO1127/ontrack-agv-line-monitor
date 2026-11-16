package com.sfaas3.team3.user.dto;

import jakarta.validation.constraints.NotNull;

/** PATCH /api/users/{employee_no} 요청. 지금은 활성 상태만 바꾼다(역할 변경은 받지 않음: ADMIN은 1명). */
public record UpdateActiveRequest(@NotNull(message = "active 값을 입력하세요.") Boolean active) {
}
