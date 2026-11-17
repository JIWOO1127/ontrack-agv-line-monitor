package com.sfaas3.team3.auth.config;

import com.sfaas3.team3.common.exception.ErrorCode;
import com.sfaas3.team3.common.exception.ErrorResponse;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.session.SessionRegistry;
import org.springframework.security.core.session.SessionRegistryImpl;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.logout.HttpStatusReturningLogoutSuccessHandler;
import org.springframework.security.web.authentication.session.ChangeSessionIdAuthenticationStrategy;
import org.springframework.security.web.authentication.session.CompositeSessionAuthenticationStrategy;
import org.springframework.security.web.authentication.session.RegisterSessionAuthenticationStrategy;
import org.springframework.security.web.authentication.session.SessionAuthenticationStrategy;
import org.springframework.security.web.context.DelegatingSecurityContextRepository;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.RequestAttributeSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfAuthenticationStrategy;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.security.web.savedrequest.NullRequestCache;
import org.springframework.security.web.session.HttpSessionEventPublisher;
import tools.jackson.databind.json.JsonMapper;

/**
 * 세션 기반 인증 설정. 로그인은 AuthController, 로그아웃은 여기의 LogoutFilter가 처리한다.
 * 401/403은 화면(HTML) 대신 ErrorResponse JSON으로 돌려준다.
 */
@Configuration
@EnableWebSecurity
public class SecurityConfig {

    private final JsonMapper jsonMapper;

    // Lombok이 없어 생성자를 직접 쓴다(기존 health 코드와 같은 방식).
    public SecurityConfig(JsonMapper jsonMapper) {
        this.jsonMapper = jsonMapper;
    }

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http, CookieCsrfTokenRepository csrfTokenRepository,
            SecurityContextRepository securityContextRepository, SessionRegistry sessionRegistry) throws Exception {
        http
                .authorizeHttpRequests(auth -> auth
                        // 비동기 디스패치(끝난 SSE 스트림 마무리)는 이미 인가를 통과한 요청의 응답을 마저 쓰는 것뿐이다.
                        // 그사이 세션이 끝났다고(로그아웃·만료) 다시 거부하면 이미 나간 응답에 예외가 나고 연결이 비정상 종료된다.
                        .dispatcherTypeMatchers(DispatcherType.ASYNC).permitAll()
                        .requestMatchers("/api/health").permitAll()
                        .requestMatchers("/api/auth/login", "/api/auth/csrf").permitAll()
                        // 오류 응답(/error)이 인증 때문에 401로 바뀌지 않게 한다.
                        .requestMatchers("/error").permitAll()
                        // 사용자 관리(interface.md §4·§5): ADMIN만. 그 밖의 API는 로그인(OPERATOR 이상)이면 된다.
                        .requestMatchers("/api/users", "/api/users/**").hasRole("ADMIN")
                        .requestMatchers("/api/audit-logs", "/api/audit-logs/**").hasRole("ADMIN")
                        // 아직 구현 전이지만 계약상 ADMIN 전용(§4)인 URL을 먼저 막아 둔다. 구현하면서 빠뜨려도 OPERATOR에게 열리지 않게.
                        // 기준정보 조회(GET /api/master-data/{sheet})는 OPERATOR라 imports만 막는다.
                        .requestMatchers(HttpMethod.POST, "/api/master-data/imports").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.GET, "/api/master-data/export").hasRole("ADMIN")
                        // 기준정보 행 삭제(master-data-admin.md 3.3): ADMIN만
                        .requestMatchers(HttpMethod.DELETE, "/api/master-data/**").hasRole("ADMIN")
                        .anyRequest().authenticated())
                // Vue는 XSRF-TOKEN 쿠키(또는 /api/auth/csrf 응답 token) 값을 X-XSRF-TOKEN 헤더로 보낸다.
                // 평문 처리기를 쓰는 이유: spa()의 처리기는 요청 속성 토큰을 XOR로 감싸서,
                // /api/auth/csrf 응답 token을 헤더로 보내면 검증에 실패한다.
                .csrf(csrf -> csrf
                        .csrfTokenRepository(csrfTokenRepository)
                        .csrfTokenRequestHandler(new CsrfTokenRequestAttributeHandler()))
                .securityContext(context -> context.securityContextRepository(securityContextRepository))
                .sessionManagement(session -> session
                        .sessionCreationPolicy(SessionCreationPolicy.IF_REQUIRED)
                        .sessionFixation(fixation -> fixation.changeSessionId())
                        // 여기서는 세션 수를 제한하지 않는다(-1). 목적은 ConcurrentSessionFilter: 관리자가 회수(만료 표시)한
                        // 세션으로 온 요청은 세션을 없애고(로그아웃 처리) 401 UNAUTHENTICATED로 끝낸다.
                        // 로그인은 AuthController가 직접 처리하므로 ADMIN 1세션 제한은 AdminSessionGuard가 한다.
                        .maximumSessions(-1)
                        .sessionRegistry(sessionRegistry)
                        .expiredSessionStrategy(event ->
                                writeError(event.getResponse(), HttpStatus.UNAUTHORIZED, ErrorCode.UNAUTHENTICATED)))
                // API 서버라 "로그인 후 원래 페이지로 이동"이 필요 없다. 익명 요청마다 세션이 생기는 것도 막는다.
                .requestCache(cache -> cache.requestCache(new NullRequestCache()))
                .formLogin(form -> form.disable())
                .httpBasic(basic -> basic.disable())
                // POST만 받고 CSRF 토큰이 필요하다. 세션 무효화 + SecurityContext 비우기 + CSRF 토큰 삭제 후 204.
                .logout(logout -> logout
                        .logoutUrl("/api/auth/logout")
                        // 세션을 무효화하기 전에 SessionRegistry에서 바로 뺀다. 관리자가 로그아웃하면
                        // 컨테이너의 세션 종료 이벤트를 기다리지 않고 다른 브라우저에서 로그인할 수 있다(AdminSessionGuard).
                        .addLogoutHandler((request, response, authentication) -> {
                            HttpSession session = request.getSession(false);
                            if (session != null) {
                                sessionRegistry.removeSessionInformation(session.getId());
                            }
                        })
                        .invalidateHttpSession(true)
                        .clearAuthentication(true)
                        .deleteCookies("JSESSIONID")
                        .logoutSuccessHandler(new HttpStatusReturningLogoutSuccessHandler(HttpStatus.NO_CONTENT)))
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint((request, response, e) ->
                                writeError(response, HttpStatus.UNAUTHORIZED, ErrorCode.UNAUTHENTICATED))
                        .accessDeniedHandler((request, response, e) ->
                                writeError(response, HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN)));
        return http.build();
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    /** JS가 읽을 수 있는 XSRF-TOKEN 쿠키(HttpOnly 아님). 세션 쿠키(JSESSIONID)는 HttpOnly 그대로. */
    @Bean
    public CookieCsrfTokenRepository csrfTokenRepository() {
        return CookieCsrfTokenRepository.withHttpOnlyFalse();
    }

    /** 기본값과 같은 구성. AuthController가 로그인 후 같은 저장소로 세션에 저장한다. */
    @Bean
    public SecurityContextRepository securityContextRepository() {
        return new DelegatingSecurityContextRepository(
                new RequestAttributeSecurityContextRepository(), new HttpSessionSecurityContextRepository());
    }

    /**
     * 로그인 시: 세션 ID 변경(session fixation 방어) → SessionRegistry에 등록(관리자 비활성화 때 찾아서 회수) → CSRF 토큰 재발급.
     * 등록은 세션 ID를 바꾼 뒤에 해야 새 ID로 남는다.
     */
    @Bean
    public SessionAuthenticationStrategy sessionAuthenticationStrategy(CookieCsrfTokenRepository csrfTokenRepository,
            SessionRegistry sessionRegistry) {
        CsrfAuthenticationStrategy csrfStrategy = new CsrfAuthenticationStrategy(csrfTokenRepository);
        csrfStrategy.setRequestHandler(new CsrfTokenRequestAttributeHandler());
        return new CompositeSessionAuthenticationStrategy(List.of(new ChangeSessionIdAuthenticationStrategy(),
                new RegisterSessionAuthenticationStrategy(sessionRegistry), csrfStrategy));
    }

    /** 사용자별 세션 목록(서버 메모리). 세션이 끝나면 HttpSessionEventPublisher의 이벤트로 목록에서 빠진다. */
    @Bean
    public SessionRegistry sessionRegistry() {
        return new SessionRegistryImpl();
    }

    /** 서블릿 세션 생성·종료·ID 변경을 Spring 이벤트로 바꾼다(SessionRegistry, SessionEventService가 받음). */
    @Bean
    public HttpSessionEventPublisher httpSessionEventPublisher() {
        return new HttpSessionEventPublisher();
    }

    /** 이미 응답이 나간 연결(끝난 SSE 스트림의 비동기 디스패치 등)에는 오류 본문을 덧붙이지 않는다. */
    private void writeError(HttpServletResponse response, HttpStatus status, ErrorCode code) throws IOException {
        if (response.isCommitted()) {
            return;
        }
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        jsonMapper.writeValue(response.getOutputStream(), ErrorResponse.of(status.value(), code));
    }
}
