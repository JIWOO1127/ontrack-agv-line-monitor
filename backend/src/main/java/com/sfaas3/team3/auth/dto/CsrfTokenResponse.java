package com.sfaas3.team3.auth.dto;

import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/** GET /api/auth/csrf 응답. token은 XSRF-TOKEN 쿠키 값과 같고, 변경 요청 때 headerName 헤더로 보낸다. */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record CsrfTokenResponse(String headerName, String parameterName, String token) {
}
