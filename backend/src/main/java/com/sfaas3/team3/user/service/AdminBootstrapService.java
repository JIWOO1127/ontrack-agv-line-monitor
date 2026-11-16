package com.sfaas3.team3.user.service;

import com.sfaas3.team3.user.domain.EmployeeNumber;
import com.sfaas3.team3.user.domain.PasswordPolicy;
import com.sfaas3.team3.user.domain.Role;
import com.sfaas3.team3.user.repository.NewUser;
import com.sfaas3.team3.user.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 최초 최상위 관리자(ADMIN) 1명을 환경 변수 값으로 만든다.
 * - ADMIN이 없을 때만 만든다. 이미 있으면 아무것도 바꾸지 않는다(비밀번호 덮어쓰기 없음).
 * - ADMIN이 2명 이상이면 자동으로 고치지 않고 예외로 시작을 멈춘다.
 * - 평문 비밀번호와 사번 전체를 로그·예외 메시지에 넣지 않는다.
 */
@Service
public class AdminBootstrapService {

    private static final Logger log = LoggerFactory.getLogger(AdminBootstrapService.class);

    public enum Result {
        CREATED,
        ALREADY_EXISTS,
        NOT_CONFIGURED
    }

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;

    public AdminBootstrapService(UserRepository userRepository, PasswordEncoder passwordEncoder) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
    }

    @Transactional
    public Result bootstrap(String employeeNo, String name, String rawPassword) {
        long adminCount = userRepository.countByRole(Role.ADMIN);
        if (adminCount > 1) {
            throw new IllegalStateException("ADMIN 계정이 " + adminCount
                    + "개 있습니다. 최상위 관리자는 1명이어야 합니다. 자동으로 고치지 않으니 DB를 확인하세요.");
        }
        if (adminCount == 1) {
            log.info("ADMIN 계정이 이미 있어 최초 관리자 등록을 건너뜁니다.");
            return Result.ALREADY_EXISTS;
        }

        boolean hasEmployeeNo = hasText(employeeNo);
        boolean hasName = hasText(name);
        boolean hasPassword = hasText(rawPassword);
        if (!hasEmployeeNo && !hasName && !hasPassword) {
            log.warn("ADMIN 계정이 없고 BOOTSTRAP_ADMIN_* 환경 변수도 없습니다. 관리자 기능을 쓸 수 없습니다.");
            return Result.NOT_CONFIGURED;
        }
        if (!hasEmployeeNo || !hasName || !hasPassword) {
            throw new IllegalStateException("BOOTSTRAP_ADMIN_EMPLOYEE_NO, BOOTSTRAP_ADMIN_NAME, "
                    + "BOOTSTRAP_ADMIN_PASSWORD를 모두 설정해야 합니다.");
        }
        if (!EmployeeNumber.isValid(employeeNo)) {
            throw new IllegalStateException("BOOTSTRAP_ADMIN_EMPLOYEE_NO는 8자리 숫자여야 합니다.");
        }
        if (!PasswordPolicy.isValid(rawPassword)) {
            throw new IllegalStateException("BOOTSTRAP_ADMIN_PASSWORD는 영문과 숫자를 각각 하나 이상 포함하고 "
                    + "72바이트 이하여야 합니다.");
        }

        NewUser admin = new NewUser(employeeNo, passwordEncoder.encode(rawPassword), name.strip(), Role.ADMIN, null);
        if (userRepository.insertIfAbsent(admin).isEmpty()) {
            throw new IllegalStateException("BOOTSTRAP_ADMIN_EMPLOYEE_NO가 이미 일반 사용자 사번으로 등록되어 있습니다.");
        }
        log.info("최초 ADMIN 계정을 만들었습니다. 사번 {}", EmployeeNumber.mask(employeeNo));
        return Result.CREATED;
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
