package com.sfaas3.team3.auth.controller;

import com.sfaas3.team3.auth.domain.LoginUser;
import com.sfaas3.team3.auth.dto.CsrfTokenResponse;
import com.sfaas3.team3.auth.dto.LoginRequest;
import com.sfaas3.team3.auth.dto.LoginUserResponse;
import com.sfaas3.team3.auth.service.AdminSessionGuard;
import com.sfaas3.team3.auth.service.AuthService;
import com.sfaas3.team3.auth.service.SessionEventService;
import com.sfaas3.team3.common.exception.BusinessException;
import com.sfaas3.team3.common.exception.ErrorCode;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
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
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * 로그인·현재 사용자·CSRF 토큰. 로그아웃(POST /api/auth/logout)은 SecurityConfig의 LogoutFilter가 처리한다.
 * 사번·비밀번호 확인은 AuthService가 하고, 여기서는 HTTP 세션에 인증을 저장하는 일만 한다.
 */
@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final AuthService authService;
    private final AdminSessionGuard adminSessionGuard;
    private final SessionEventService sessionEventService;
    private final SessionAuthenticationStrategy sessionAuthenticationStrategy;
    private final SecurityContextRepository securityContextRepository;
    private final SecurityContextHolderStrategy securityContextHolderStrategy =
            SecurityContextHolder.getContextHolderStrategy();

    public AuthController(AuthService authService, AdminSessionGuard adminSessionGuard,
            SessionEventService sessionEventService,
            SessionAuthenticationStrategy sessionAuthenticationStrategy,
            SecurityContextRepository securityContextRepository) {
        this.authService = authService;
        this.adminSessionGuard = adminSessionGuard;
        this.sessionEventService = sessionEventService;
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
        // 자격 증명이 틀리면 여기서 401 INVALID_CREDENTIALS, 맞지만 비활성 계정이면 401 ACCOUNT_DEACTIVATED
        // (세션·마지막 로그인 시각을 건드리기 전). 중복 로그인 여부는 자격 증명이 맞을 때만 알려 준다.
        LoginUser loginUser = authService.authenticate(request.employeeNo(), request.password());

        // 비밀번호는 Authentication에 남기지 않는다(credentials = null).
        Authentication authentication = UsernamePasswordAuthenticationToken.authenticated(
                loginUser, null, List.of(new SimpleGrantedAuthority(loginUser.authority())));

        // ADMIN에게 다른 활성 세션이 있으면 409 ADMIN_ALREADY_LOGGED_IN: 아래 블록(기록·세션 생성)은 실행되지 않는다.
        adminSessionGuard.openSession(loginUser, httpRequest, () -> {
            authService.recordLogin(loginUser.id());
            // 세션 ID 변경(session fixation 방어) + SessionRegistry 등록 + CSRF 토큰 재발급.
            sessionAuthenticationStrategy.onAuthentication(authentication, httpRequest, httpResponse);

            SecurityContext context = securityContextHolderStrategy.createEmptyContext();
            context.setAuthentication(authentication);
            securityContextHolderStrategy.setContext(context);
            // Spring Security 6+는 자동 저장하지 않으므로 세션에 직접 저장한다.
            securityContextRepository.saveContext(context, httpRequest, httpResponse);
        });

        // 세션 등록(위 strategy) 뒤 활성 상태를 다시 본다. 그사이 비활성화가 커밋됐으면 이 세션을 버린다.
        // 비밀번호는 이미 맞았으므로 authenticate가 비활성 계정을 만났을 때와 같은 ACCOUNT_DEACTIVATED를 준다.
        if (!authService.isStillActive(loginUser)) {
            securityContextHolderStrategy.clearContext();
            HttpSession session = httpRequest.getSession(false);
            if (session != null) {
                adminSessionGuard.release(session);
                session.invalidate();
            }
            throw new BusinessException(ErrorCode.ACCOUNT_DEACTIVATED);
        }

        renderNewCsrfCookie(httpRequest);
        return LoginUserResponse.from(loginUser);
    }

    @GetMapping("/me")
    public LoginUserResponse me(@AuthenticationPrincipal LoginUser loginUser) {
        if (loginUser == null) {
            throw new BusinessException(ErrorCode.UNAUTHENTICATED);
        }
        return LoginUserResponse.from(loginUser);
    }

    /**
     * 세션 상태 실시간 통지(SSE, text/event-stream). 연결할 때 보안 필터가 세션을 확인한다(회수·만료면 401).
     * 이벤트: ready(연결됨), session-revoked(관리자가 계정을 비활성화), session-ended(로그아웃·만료).
     */
    @GetMapping("/events")
    public SseEmitter events(@AuthenticationPrincipal LoginUser loginUser, HttpServletRequest httpRequest) {
        HttpSession session = httpRequest.getSession(false);
        if (loginUser == null || session == null) {
            throw new BusinessException(ErrorCode.UNAUTHENTICATED);
        }
        return sessionEventService.subscribe(loginUser.id(), session.getId());
    }

    /** 재발급된 CSRF 토큰을 지금 응답의 XSRF-TOKEN 쿠키로 내려 보낸다(프론트가 /csrf를 다시 부르지 않아도 되게). */
    private static void renderNewCsrfCookie(HttpServletRequest request) {
        if (request.getAttribute(CsrfToken.class.getName()) instanceof CsrfToken token) {
            token.getToken();
        }
    }
}
