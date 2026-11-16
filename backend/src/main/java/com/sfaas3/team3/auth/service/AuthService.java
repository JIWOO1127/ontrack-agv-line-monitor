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
 * 없는 사번, 틀린 비밀번호는 밖에서 구별할 수 없게 모두 INVALID_CREDENTIALS로 던진다(비활성 계정이어도 비밀번호가 틀리면 같음).
 * 비밀번호까지 맞은 비활성 계정에만 ACCOUNT_DEACTIVATED로 계정 상태를 알려 준다.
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

    /**
     * 자격 증명만 확인한다(마지막 로그인 시간은 바꾸지 않음). 세션을 만들 수 있을 때 recordLogin을 따로 부른다.
     * 관리자 중복 로그인(409)처럼 자격 증명은 맞지만 거절되는 로그인이 기록되지 않게 하기 위해서다.
     */
    @Transactional(readOnly = true)
    public LoginUser authenticate(String employeeNo, String rawPassword) {
        String password = usablePassword(rawPassword);
        Optional<User> found = EmployeeNumber.isValid(employeeNo)
                ? userRepository.findByEmployeeNo(employeeNo)
                : Optional.empty();

        // 비밀번호를 먼저 비교하고 active를 나중에 본다: 비밀번호가 맞은 요청에만 계정 상태를 알려 주기 위해서다.
        boolean passwordMatches = passwordEncoder.matches(password, found.map(User::passwordHash).orElse(dummyHash));
        User user = found.filter(u -> passwordMatches && rawPassword != null)
                .orElseThrow(() -> new BusinessException(ErrorCode.INVALID_CREDENTIALS));
        if (!user.active()) {
            throw new BusinessException(ErrorCode.ACCOUNT_DEACTIVATED);
        }

        return new LoginUser(user.id(), user.employeeNo(), user.name(), user.role());
    }

    /** 로그인 세션을 만들기로 확정된 뒤 마지막 로그인 시간을 기록한다. */
    @Transactional
    public void recordLogin(long userId) {
        userRepository.updateLastLoginAt(userId);
    }

    /**
     * 로그인 세션을 등록한 뒤 DB에서 활성 상태를 다시 읽는다(login 트랜잭션과 별도, 커밋된 최신 값).
     * login의 활성 확인과 세션 등록 사이에 비활성화가 커밋되면, 그 회수는 아직 등록되지 않은 이 세션을 찾지 못한다.
     * 등록 → 재확인 순서로 하면 둘 중 하나는 반드시 상대를 본다: 재확인이 비활성을 보거나, 회수가 이 세션을 찾는다.
     */
    @Transactional(readOnly = true)
    public boolean isStillActive(LoginUser loginUser) {
        return userRepository.findByEmployeeNo(loginUser.employeeNo())
                .filter(u -> u.id() == loginUser.id())
                .map(User::active)
                .orElse(false);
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
