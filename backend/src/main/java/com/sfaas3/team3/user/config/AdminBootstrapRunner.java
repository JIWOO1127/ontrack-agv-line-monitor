package com.sfaas3.team3.user.config;

import com.sfaas3.team3.user.service.AdminBootstrapService;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * 애플리케이션 시작 시 최초 ADMIN을 등록한다(규칙은 AdminBootstrapService).
 * 비밀번호를 필드에 들고 있지 않도록 실행 시점에 환경 변수를 읽는다.
 * 예외가 나면 애플리케이션 시작이 멈춘다(예: ADMIN이 2명 이상).
 */
@Component
public class AdminBootstrapRunner implements ApplicationRunner {

    private final AdminBootstrapService adminBootstrapService;
    private final Environment environment;

    public AdminBootstrapRunner(AdminBootstrapService adminBootstrapService, Environment environment) {
        this.adminBootstrapService = adminBootstrapService;
        this.environment = environment;
    }

    @Override
    public void run(ApplicationArguments args) {
        adminBootstrapService.bootstrap(
                environment.getProperty("BOOTSTRAP_ADMIN_EMPLOYEE_NO"),
                environment.getProperty("BOOTSTRAP_ADMIN_NAME"),
                environment.getProperty("BOOTSTRAP_ADMIN_PASSWORD"));
    }
}
