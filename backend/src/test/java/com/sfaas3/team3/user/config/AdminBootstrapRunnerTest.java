package com.sfaas3.team3.user.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sfaas3.team3.user.domain.Role;
import com.sfaas3.team3.user.repository.InMemoryUserRepository;
import com.sfaas3.team3.user.service.AdminBootstrapService;
import org.junit.jupiter.api.Test;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

class AdminBootstrapRunnerTest {

    final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder(4);
    final InMemoryUserRepository repository = new InMemoryUserRepository();
    final AdminBootstrapService service = new AdminBootstrapService(repository, encoder);

    @Test
    void 환경변수_값으로_ADMIN을_만들고_다시_실행해도_하나() throws Exception {
        MockEnvironment env = new MockEnvironment()
                .withProperty("BOOTSTRAP_ADMIN_EMPLOYEE_NO", "00000001")
                .withProperty("BOOTSTRAP_ADMIN_NAME", "관리자")
                .withProperty("BOOTSTRAP_ADMIN_PASSWORD", "admin1234");
        AdminBootstrapRunner runner = new AdminBootstrapRunner(service, env);

        runner.run(new DefaultApplicationArguments());
        runner.run(new DefaultApplicationArguments());

        assertThat(repository.countByRole(Role.ADMIN)).isEqualTo(1);
        assertThat(repository.findByEmployeeNo("00000001")).isPresent();
    }

    @Test
    void ADMIN이_2명_이상이면_run이_예외를_던져_애플리케이션_시작이_멈춘다() {
        repository.seed("00000001", encoder.encode("a1"), "관리자1", Role.ADMIN, true);
        repository.seed("00000002", encoder.encode("a1"), "관리자2", Role.ADMIN, true);
        AdminBootstrapRunner runner = new AdminBootstrapRunner(service, new MockEnvironment());

        // ApplicationRunner가 예외를 던지면 SpringApplication.run이 실패한다.
        assertThatThrownBy(() -> runner.run(new DefaultApplicationArguments()))
                .isInstanceOf(IllegalStateException.class);
    }
}
