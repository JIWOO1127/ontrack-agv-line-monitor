package com.sfaas3.team3.user.service;

import com.sfaas3.team3.common.exception.BusinessException;
import com.sfaas3.team3.common.exception.ErrorCode;
import com.sfaas3.team3.user.domain.EmployeeNumber;
import com.sfaas3.team3.user.domain.PasswordPolicy;
import com.sfaas3.team3.user.domain.Role;
import com.sfaas3.team3.user.domain.User;
import com.sfaas3.team3.user.repository.NewUser;
import com.sfaas3.team3.user.repository.UserRepository;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 최상위 관리자가 하는 사용자 관리: 일반 사용자 계정 발급, 활성화 상태 변경.
 * ADMIN 생성·역할 변경 기능은 의도적으로 없다.
 */
@Service
public class UserService {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;

    public UserService(UserRepository userRepository, PasswordEncoder passwordEncoder) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
    }

    /** 역할은 항상 USER. 같은 사번이 있으면 아무것도 바꾸지 않고 USER_ALREADY_EXISTS. */
    @Transactional
    public User createUser(long adminId, String employeeNo, String name, String rawPassword) {
        if (!EmployeeNumber.isValid(employeeNo)) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "사번은 8자리 숫자여야 합니다.");
        }
        if (!PasswordPolicy.isValid(rawPassword)) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR,
                    "비밀번호는 영문과 숫자를 각각 하나 이상 포함하고 72바이트 이하여야 합니다.");
        }
        NewUser newUser = new NewUser(employeeNo, passwordEncoder.encode(rawPassword), name, Role.USER, adminId);
        return userRepository.insertIfAbsent(newUser)
                .orElseThrow(() -> new BusinessException(ErrorCode.USER_ALREADY_EXISTS));
    }

    /** USER 계정에만 적용한다. ADMIN(= 요청한 관리자 자신)은 바꿀 수 없다. 같은 값이면 그대로 돌려준다. */
    @Transactional
    public User changeActive(long adminId, String employeeNo, boolean active) {
        User target = userRepository.findByEmployeeNo(employeeNo)
                .orElseThrow(() -> new BusinessException(ErrorCode.USER_NOT_FOUND));
        if (target.role() != Role.USER) {
            throw new BusinessException(ErrorCode.ADMIN_OPERATION_NOT_ALLOWED);
        }
        // SQL에서도 role = 'USER' 조건을 한 번 더 건다(동시 변경 대비).
        return userRepository.updateActiveOfUserRole(target.id(), active, adminId)
                .orElseThrow(() -> new BusinessException(ErrorCode.USER_NOT_FOUND));
    }
}
