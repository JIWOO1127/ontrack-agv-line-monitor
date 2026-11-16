package com.sfaas3.team3.user.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sfaas3.team3.user.domain.Role;
import com.sfaas3.team3.user.domain.User;
import com.sfaas3.team3.user.repository.InMemoryUserRepository;
import com.sfaas3.team3.user.service.AdminBootstrapService.Result;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

@ExtendWith(OutputCaptureExtension.class)
class AdminBootstrapServiceTest {

    static final String EMPLOYEE_NO = "00000001";
    static final String PASSWORD = "admin1234";

    final PasswordEncoder encoder = new BCryptPasswordEncoder(4);
    InMemoryUserRepository repository;
    AdminBootstrapService service;

    @BeforeEach
    void setUp() {
        repository = new InMemoryUserRepository();
        service = new AdminBootstrapService(repository, encoder);
    }

    @Test
    void ADMIN이_없으면_한_번만_만들고_두_번째는_건너뛴다() {
        assertThat(service.bootstrap(EMPLOYEE_NO, "관리자", PASSWORD)).isEqualTo(Result.CREATED);
        assertThat(service.bootstrap(EMPLOYEE_NO, "관리자", PASSWORD)).isEqualTo(Result.ALREADY_EXISTS);

        assertThat(repository.countByRole(Role.ADMIN)).isEqualTo(1);
        User admin = repository.findByEmployeeNo(EMPLOYEE_NO).orElseThrow();
        assertThat(admin.role()).isEqualTo(Role.ADMIN);
        assertThat(admin.active()).isTrue();
        assertThat(admin.createdBy()).isNull();
        assertThat(encoder.matches(PASSWORD, admin.passwordHash())).isTrue();
    }

    @Test
    void 기존_ADMIN이_있으면_환경변수_비밀번호로_덮어쓰지_않는다() {
        User existing = repository.seed(EMPLOYEE_NO, encoder.encode("original1"), "관리자", Role.ADMIN, true);

        Result result = service.bootstrap(EMPLOYEE_NO, "새이름", "changed99");

        assertThat(result).isEqualTo(Result.ALREADY_EXISTS);
        User after = repository.findByEmployeeNo(EMPLOYEE_NO).orElseThrow();
        assertThat(after.passwordHash()).isEqualTo(existing.passwordHash());
        assertThat(after.name()).isEqualTo("관리자");
    }

    @Test
    void 다른_사번의_ADMIN이_이미_있어도_새로_만들지_않는다() {
        repository.seed("00000009", encoder.encode("original1"), "관리자", Role.ADMIN, true);

        assertThat(service.bootstrap(EMPLOYEE_NO, "관리자", PASSWORD)).isEqualTo(Result.ALREADY_EXISTS);
        assertThat(repository.countByRole(Role.ADMIN)).isEqualTo(1);
    }

    @Test
    void ADMIN이_2명_이상이면_시작을_거부하고_고치지_않는다() {
        repository.seed("00000001", encoder.encode("a1"), "관리자1", Role.ADMIN, true);
        repository.seed("00000002", encoder.encode("a1"), "관리자2", Role.ADMIN, true);

        assertThatThrownBy(() -> service.bootstrap(EMPLOYEE_NO, "관리자", PASSWORD))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("ADMIN");
        // 환경변수가 없어도 같은 검사를 한다.
        assertThatThrownBy(() -> service.bootstrap(null, null, null))
                .isInstanceOf(IllegalStateException.class);

        assertThat(repository.countByRole(Role.ADMIN)).isEqualTo(2);
    }

    @Test
    void 환경변수가_모두_없으면_만들지_않고_계속_실행() {
        assertThat(service.bootstrap(null, "", "  ")).isEqualTo(Result.NOT_CONFIGURED);
        assertThat(repository.all()).isEmpty();
    }

    @Test
    void 환경변수가_일부만_있으면_시작을_거부() {
        assertThatThrownBy(() -> service.bootstrap(EMPLOYEE_NO, "관리자", ""))
                .isInstanceOf(IllegalStateException.class);
        assertThat(repository.all()).isEmpty();
    }

    @Test
    void 환경변수_값이_규칙에_맞지_않으면_시작을_거부하고_값은_메시지에_넣지_않는다() {
        assertThatThrownBy(() -> service.bootstrap("1234", "관리자", PASSWORD))
                .isInstanceOf(IllegalStateException.class)
                .message().doesNotContain("1234").doesNotContain(PASSWORD);
        assertThatThrownBy(() -> service.bootstrap(EMPLOYEE_NO, "관리자", "nodigitpassword"))
                .isInstanceOf(IllegalStateException.class)
                .message().doesNotContain("nodigitpassword");
        assertThat(repository.all()).isEmpty();
    }

    @Test
    void bootstrap_사번이_이미_USER로_있으면_시작을_거부() {
        repository.seed(EMPLOYEE_NO, encoder.encode("user1234"), "직원", Role.OPERATOR, true);

        assertThatThrownBy(() -> service.bootstrap(EMPLOYEE_NO, "관리자", PASSWORD))
                .isInstanceOf(IllegalStateException.class);
        assertThat(repository.countByRole(Role.ADMIN)).isZero();
    }

    @Test
    void 로그에_평문_비밀번호와_사번_전체가_나오지_않는다(CapturedOutput output) {
        service.bootstrap(EMPLOYEE_NO, "관리자", PASSWORD);
        service.bootstrap(EMPLOYEE_NO, "관리자", PASSWORD);

        assertThat(output.getAll()).contains("******01");
        assertThat(output.getAll()).doesNotContain(PASSWORD).doesNotContain(EMPLOYEE_NO);
    }
}
