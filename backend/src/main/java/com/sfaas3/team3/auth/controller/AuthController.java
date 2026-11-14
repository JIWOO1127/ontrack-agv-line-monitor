package com.sfaas3.team3.auth.controller;

import com.sfaas3.team3.auth.domain.LoginUser;
import com.sfaas3.team3.auth.dto.CsrfTokenResponse;
import com.sfaas3.team3.auth.dto.LoginRequest;
import com.sfaas3.team3.auth.dto.LoginUserResponse;
import com.sfaas3.team3.auth.service.AuthService;
import com.sfaas3.team3.common.exception.BusinessException;
import com.sfaas3.team3.common.exception.ErrorCode;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.context.SecurityContextHolderStrategy;
import org.springframework.security.web.authentication.session.SessionAuthenticationStrategy;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 로그인·현재 사용자·CSRF 토큰. 로그아웃(POST /api/auth/logout)은 SecurityConfig의 LogoutFilter가 처리한다.
 * 사번·비밀번호 확인은 AuthService가 하고, 여기서는 HTTP 세션에 인증을 저장하는 일만 한다.
 */
@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final AuthService authService;
    private final SessionAuthenticationStrategy sessionAuthenticationStrategy;
    private final SecurityContextRepository securityContextRepository;
    private final SecurityContextHolderStrategy securityContextHolderStrategy =
            SecurityContextHolder.getContextHolderStrategy();

    public AuthController(AuthService authService, SessionAuthenticationStrategy sessionAuthenticationStrategy,
            SecurityContextRepository securityContextRepository) {
        this.authService = authService;
        this.sessionAuthenticationStrategy = sessionAuthenticationStrategy;
        this.securityContextRepository = securityContextRepository;
    }

    /** 호출하면 XSRF-TOKEN 쿠키도 같이 내려간다. 응답 token = 쿠키 값. */
    @GetMapping("/csrf")
    public CsrfTokenResponse csrf(CsrfToken csrfToken) {
        return new CsrfTokenResponse(csrfToken.getHeaderName(), csrfToken.getParameterName(), csrfToken.getToken());
    }

    @PostMapping("/login")
    public LoginUserResponse login(@Valid @RequestBody LoginRequest request,
            HttpServletRequest httpRequest, HttpServletResponse httpResponse) {
        LoginUser loginUser = authService.login(request.employeeNo(), request.password());

        // 비밀번호는 Authentication에 남기지 않는다(credentials = null).
        Authentication authentication = UsernamePasswordAuthenticationToken.authenticated(
                loginUser, null, List.of(new SimpleGrantedAuthority(loginUser.authority())));
        // 세션 ID 변경(session fixation 방어) + CSRF 토큰 재발급.
        sessionAuthenticationStrategy.onAuthentication(authentication, httpRequest, httpResponse);

        SecurityContext context = securityContextHolderStrategy.createEmptyContext();
        context.setAuthentication(authentication);
        securityContextHolderStrategy.setContext(context);
        // Spring Security 6+는 자동 저장하지 않으므로 세션에 직접 저장한다.
        securityContextRepository.saveContext(context, httpRequest, httpResponse);

        renderNewCsrfCookie(httpRequest);
        return LoginUserResponse.from(loginUser);
    }

    @GetMapping("/me")
    public LoginUserResponse me(@AuthenticationPrincipal LoginUser loginUser) {
        if (loginUser == null) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }
        return LoginUserResponse.from(loginUser);
    }

    /** 재발급된 CSRF 토큰을 지금 응답의 XSRF-TOKEN 쿠키로 내려 보낸다(프론트가 /csrf를 다시 부르지 않아도 되게). */
    private static void renderNewCsrfCookie(HttpServletRequest request) {
        if (request.getAttribute(CsrfToken.class.getName()) instanceof CsrfToken token) {
            token.getToken();
        }
    }
}
