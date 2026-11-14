package com.sfaas3.team3.auth.dto;

/** GET /api/auth/csrf 응답. token은 XSRF-TOKEN 쿠키 값과 같고, 변경 요청 때 headerName 헤더로 보낸다. */
public record CsrfTokenResponse(String headerName, String parameterName, String token) {
}
