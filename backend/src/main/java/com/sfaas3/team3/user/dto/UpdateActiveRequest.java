package com.sfaas3.team3.user.dto;

import jakarta.validation.constraints.NotNull;

/** PATCH /api/admin/users/{employeeNo}/active 요청. */
public record UpdateActiveRequest(@NotNull(message = "active 값을 입력하세요.") Boolean active) {
}
