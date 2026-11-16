package com.sfaas3.team3.auth.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.sfaas3.team3.auth.domain.LoginUser;
import com.sfaas3.team3.common.exception.BusinessException;
import com.sfaas3.team3.common.exception.ErrorCode;
import com.sfaas3.team3.user.domain.Role;
import com.sfaas3.team3.user.domain.User;
import com.sfaas3.team3.user.repository.InMemoryUserRepository;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

class AuthServiceTest {

    final AtomicInteger matchesCalls = new AtomicInteger();
    final PasswordEncoder bcrypt = new BCryptPasswordEncoder(4);
    // Security 7의 BCryptPasswordEncoder.matches는 final이라, 감싸서 호출 횟수를 센다.
    final PasswordEncoder encoder = new PasswordEncoder() {
        @Override
        public String encode(CharSequence rawPassword) {
            return bcrypt.encode(rawPassword);
        }

        @Override
        public boolean matches(CharSequence rawPassword, String encodedPassword) {
            matchesCalls.incrementAndGet();
            return bcrypt.matches(rawPassword, encodedPassword);
        }
    };

    InMemoryUserRepository repository;
    AuthService service;
    User admin;
    User user;
    User inactive;

    @BeforeEach
    void setUp() {
        repository = new InMemoryUserRepository();
        admin = repository.seed("00000001", encoder.encode("admin1234"), "관리자", Role.ADMIN, true);
        user = repository.seed("12345678", encoder.encode("user1234"), "홍길동", Role.OPERATOR, true);
        inactive = repository.seed("22222222", encoder.encode("user1234"), "퇴사자", Role.OPERATOR, false);
        service = new AuthService(repository, encoder);
        matchesCalls.set(0);
    }

    @Test
    void ADMIN_로그인_성공_lastLoginAt_갱신() {
        LoginUser result = service.authenticate("00000001", "admin1234");
        service.recordLogin(result.id());

        assertThat(result.id()).isEqualTo(admin.id());
        assertThat(result.employeeNo()).isEqualTo("00000001");
        assertThat(result.name()).isEqualTo("관리자");
        assertThat(result.role()).isEqualTo(Role.ADMIN);
        assertThat(repository.findByEmployeeNo("00000001").orElseThrow().lastLoginAt()).isNotNull();
    }

    @Test
    void USER_로그인_성공() {
        LoginUser result = service.authenticate("12345678", "user1234");
        service.recordLogin(result.id());

        assertThat(result.role()).isEqualTo(Role.OPERATOR);
        assertThat(repository.findByEmployeeNo("12345678").orElseThrow().lastLoginAt()).isNotNull();
    }

    @Test
    void 없는_사번_틀린_비밀번호는_비활성_계정이어도_같은_INVALID_CREDENTIALS() {
        BusinessException unknown = loginFails("99999999", "user1234");
        BusinessException wrongPassword = loginFails("12345678", "wrong1234");
        BusinessException disabledWrongPassword = loginFails("22222222", "wrong1234");

        assertThat(unknown.errorCode()).isEqualTo(ErrorCode.INVALID_CREDENTIALS);
        assertThat(wrongPassword.errorCode()).isEqualTo(ErrorCode.INVALID_CREDENTIALS);
        assertThat(disabledWrongPassword.errorCode()).isEqualTo(ErrorCode.INVALID_CREDENTIALS);
        assertThat(wrongPassword.getMessage()).isEqualTo(unknown.getMessage())
                .isEqualTo(disabledWrongPassword.getMessage());
    }

    @Test
    void 비활성_계정에_비밀번호가_맞으면_ACCOUNT_DEACTIVATED() {
        BusinessException disabled = loginFails("22222222", "user1234");

        assertThat(disabled.errorCode()).isEqualTo(ErrorCode.ACCOUNT_DEACTIVATED);
        assertThat(disabled.getMessage()).isEqualTo("비활성화 된 계정입니다.");
        assertThat(repository.findByEmployeeNo("22222222").orElseThrow().lastLoginAt()).isNull();
    }

    @Test
    void 자격_증명_확인만으로는_lastLoginAt을_갱신하지_않는다() {
        // 관리자 중복 로그인(409)으로 거절되면 recordLogin을 부르지 않으므로 마지막 로그인 시간이 그대로다.
        LoginUser result = service.authenticate("00000001", "admin1234");

        assertThat(result.id()).isEqualTo(admin.id());
        assertThat(repository.findByEmployeeNo("00000001").orElseThrow().lastLoginAt()).isNull();
    }

    @Test
    void 실패하면_lastLoginAt을_갱신하지_않는다() {
        loginFails("12345678", "wrong1234");
        loginFails("22222222", "user1234");

        assertThat(repository.findByEmployeeNo("12345678").orElseThrow().lastLoginAt()).isNull();
        assertThat(repository.findByEmployeeNo("22222222").orElseThrow().lastLoginAt()).isNull();
    }

    @Test
    void 없는_사번도_비밀번호_비교를_한_번_해서_응답_시간_차이를_줄인다() {
        loginFails("99999999", "user1234");
        assertThat(matchesCalls.get()).isEqualTo(1);

        loginFails("22222222", "user1234");
        assertThat(matchesCalls.get()).isEqualTo(2);
    }

    @Test
    void 사번_형식이_틀리거나_비밀번호가_비어도_같은_INVALID_CREDENTIALS() {
        assertThat(loginFails("1234", "user1234").errorCode()).isEqualTo(ErrorCode.INVALID_CREDENTIALS);
        assertThat(loginFails("12345678", null).errorCode()).isEqualTo(ErrorCode.INVALID_CREDENTIALS);
    }

    private BusinessException loginFails(String employeeNo, String password) {
        BusinessException e = catchThrowableOfType(BusinessException.class, () -> service.authenticate(employeeNo, password));
        assertThat(e).as("로그인이 실패해야 한다").isNotNull();
        return e;
    }
}
