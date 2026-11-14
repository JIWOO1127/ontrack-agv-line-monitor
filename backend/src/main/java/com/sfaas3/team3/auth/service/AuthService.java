package com.sfaas3.team3.auth.service;

import com.sfaas3.team3.auth.domain.LoginUser;
import com.sfaas3.team3.common.exception.BusinessException;
import com.sfaas3.team3.common.exception.ErrorCode;
import com.sfaas3.team3.user.domain.EmployeeNumber;
import com.sfaas3.team3.user.domain.PasswordPolicy;
import com.sfaas3.team3.user.domain.User;
import com.sfaas3.team3.user.repository.UserRepository;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 사번·비밀번호 확인. 세션 저장은 HTTP 일이므로 AuthController가 한다.
 * 없는 사번, 틀린 비밀번호, 비활성 사용자를 밖에서 구별할 수 없게 모두 INVALID_CREDENTIALS로 던진다.
 */
@Service
public class AuthService {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;

    /** 없는 사번일 때도 BCrypt 비교를 한 번 해서 응답 시간으로 사번 존재 여부가 드러나지 않게 한다. */
    private final String dummyHash;

    public AuthService(UserRepository userRepository, PasswordEncoder passwordEncoder) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.dummyHash = passwordEncoder.encode("timing-dummy-0");
    }

    @Transactional
    public LoginUser login(String employeeNo, String rawPassword) {
        String password = usablePassword(rawPassword);
        Optional<User> found = EmployeeNumber.isValid(employeeNo)
                ? userRepository.findByEmployeeNo(employeeNo)
                : Optional.empty();

        // 비밀번호를 먼저 비교하고 active를 나중에 본다: 비활성 사용자도 같은 시간이 걸리게.
        boolean passwordMatches = passwordEncoder.matches(password, found.map(User::passwordHash).orElse(dummyHash));
        User user = found.filter(u -> passwordMatches && rawPassword != null && u.active())
                .orElseThrow(() -> new BusinessException(ErrorCode.INVALID_CREDENTIALS));

        userRepository.updateLastLoginAt(user.id());
        return new LoginUser(user.id(), user.employeeNo(), user.name(), user.role());
    }

    /** null이거나 BCrypt 한계를 넘는 값은 어떤 해시와도 맞지 않는 빈 문자열로 비교한다. */
    private static String usablePassword(String rawPassword) {
        if (rawPassword == null
                || rawPassword.getBytes(StandardCharsets.UTF_8).length > PasswordPolicy.MAX_BYTES) {
            return "";
        }
        return rawPassword;
    }
}
