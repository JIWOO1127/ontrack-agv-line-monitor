package com.sfaas3.team3.auth.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sfaas3.team3.health.repository.DbClock;
import com.sfaas3.team3.support.FakeUserRepositoryConfig;
import jakarta.servlet.Filter;
import jakarta.servlet.http.Cookie;
import java.time.OffsetDateTime;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextImpl;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.WebApplicationContext;

/**
 * Spring Security 접근 규칙 테스트.
 * spring-security-test가 없으므로 보안 필터를 MockMvc에 직접 붙이고,
 * 로그인 상태는 세션에 SecurityContext를 넣어 만든다(세션 인증 방식과 같은 경로).
 * DB 없이 돌도록 DbClock과 UserRepository는 가짜로 바꾼다.
 */
@SpringBootTest
@Import(FakeUserRepositoryConfig.class)
class SecurityConfigTest {

    @Autowired
    WebApplicationContext context;

    @Autowired
    PasswordEncoder passwordEncoder;

    MockMvc mvc;

    @BeforeEach
    void setUp() {
        Filter securityFilter = context.getBean("springSecurityFilterChain", Filter.class);
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(securityFilter).build();
    }

    @Test
    void health는_인증_없이_200() throws Exception {
        mvc.perform(get("/api/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));
    }

    @Test
    void 보호된_API를_인증_없이_호출하면_401_JSON() throws Exception {
        mvc.perform(get("/api/test-probe"))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"))
                .andExpect(jsonPath("$.message").value("인증이 필요합니다."));
    }

    @Test
    void 보호된_API를_USER로_호출하면_200() throws Exception {
        mvc.perform(get("/api/test-probe").session(sessionWithRole("OPERATOR")))
                .andExpect(status().isOk());
    }

    @Test
    void admin_API를_USER로_호출하면_403_JSON() throws Exception {
        mvc.perform(get("/api/users/test-probe").session(sessionWithRole("OPERATOR")))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.code").value("FORBIDDEN"))
                .andExpect(jsonPath("$.message").value("권한이 없습니다."));
    }

    @Test
    void admin_API를_인증_없이_호출하면_401() throws Exception {
        mvc.perform(get("/api/users/test-probe"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
    }

    @Test
    void admin_API를_ADMIN으로_호출하면_200() throws Exception {
        mvc.perform(get("/api/users/test-probe").session(sessionWithRole("ADMIN")))
                .andExpect(status().isOk());
    }

    @Test
    void auth_login과_csrf는_인증_없이_접근_가능() throws Exception {
        // 컨트롤러가 생겨서 404 대신 실제 응답을 본다. 인증 없이도 UNAUTHORIZED(401 진입점)로 막히지 않아야 한다.
        mvc.perform(get("/api/auth/csrf")).andExpect(status().isOk());
        String token = "test-csrf-token";
        mvc.perform(post("/api/auth/login")
                        .cookie(new Cookie("XSRF-TOKEN", token))
                        .header("X-XSRF-TOKEN", token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"employee_no\":\"99999999\",\"password\":\"none1234\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
    }

    @Test
    void CSRF_토큰_없는_POST는_로그인했어도_403() throws Exception {
        mvc.perform(post("/api/test-probe").session(sessionWithRole("OPERATOR")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
    }

    @Test
    void CSRF_토큰_없는_로그인_POST도_403() throws Exception {
        mvc.perform(post("/api/auth/login"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
    }

    @Test
    void 쿠키와_헤더의_CSRF_토큰이_같으면_POST_통과() throws Exception {
        // CookieCsrfTokenRepository: XSRF-TOKEN 쿠키 값과 X-XSRF-TOKEN 헤더 값이 같아야 한다.
        String token = "test-csrf-token";
        mvc.perform(post("/api/test-probe")
                        .session(sessionWithRole("OPERATOR"))
                        .cookie(new Cookie("XSRF-TOKEN", token))
                        .header("X-XSRF-TOKEN", token))
                .andExpect(status().isOk());
    }

    @Test
    void 기본_로그인_화면은_없다() throws Exception {
        // formLogin을 쓰지 않으므로 /login 페이지가 생성되지 않고 401 JSON이 나온다.
        mvc.perform(get("/login"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
    }

    @Test
    void PasswordEncoder는_BCrypt() {
        assertThat(passwordEncoder).isInstanceOf(BCryptPasswordEncoder.class);
        String hash = passwordEncoder.encode("pw-1234");
        assertThat(hash).isNotEqualTo("pw-1234");
        assertThat(passwordEncoder.matches("pw-1234", hash)).isTrue();
    }

    private static MockHttpSession sessionWithRole(String role) {
        var auth = UsernamePasswordAuthenticationToken.authenticated(
                "tester", null, List.of(new SimpleGrantedAuthority("ROLE_" + role)));
        MockHttpSession session = new MockHttpSession();
        session.setAttribute(
                HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY, new SecurityContextImpl(auth));
        return session;
    }

    @TestConfiguration
    static class TestBeans {

        @Bean
        @Primary
        DbClock fakeDbClock() {
            return () -> OffsetDateTime.parse("2026-11-14T09:00:00+09:00");
        }

        @Bean
        TestProbeController testProbeController() {
            return new TestProbeController();
        }
    }

    /** 테스트 전용: 보호된 API와 관리자 API 자리를 대신한다. 운영 코드에는 없다. */
    @RestController
    static class TestProbeController {

        @GetMapping("/api/test-probe")
        String probe() {
            return "ok";
        }

        @PostMapping("/api/test-probe")
        String postProbe() {
            return "ok";
        }

        @GetMapping("/api/users/test-probe")
        String adminProbe() {
            return "ok";
        }
    }
}
