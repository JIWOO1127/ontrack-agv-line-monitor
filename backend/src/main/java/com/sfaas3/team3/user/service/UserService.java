package com.sfaas3.team3.user.service;

import com.sfaas3.team3.common.exception.BusinessException;
import com.sfaas3.team3.common.exception.ErrorCode;
import com.sfaas3.team3.user.domain.EmployeeNumber;
import com.sfaas3.team3.user.domain.PasswordPolicy;
import com.sfaas3.team3.user.domain.Role;
import com.sfaas3.team3.user.domain.User;
import com.sfaas3.team3.user.domain.UserDeactivatedEvent;
import com.sfaas3.team3.user.repository.NewUser;
import com.sfaas3.team3.user.repository.UserRepository;
import com.sfaas3.team3.user.repository.UserSummary;
import java.util.List;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 최상위 관리자가 하는 사용자 관리: 일반 사용자 계정 발급, 활성화 상태 변경.
 * ADMIN 생성·역할 변경 기능은 의도적으로 없다.
 */
@Service
public class UserService {

    public static final int DEFAULT_PAGE_SIZE = 20;
    public static final int MAX_PAGE_SIZE = 100;

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final ApplicationEventPublisher events;

    public UserService(UserRepository userRepository, PasswordEncoder passwordEncoder,
            ApplicationEventPublisher events) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.events = events;
    }

    /**
     * 일반 사용자(USER) 계정 목록: 계정당 한 줄(현재 상태), 활성·비활성 모두, 사번 오름차순. ADMIN은 넣지 않는다.
     * page는 0부터. 범위 밖 페이지는 빈 items(전체 건수는 그대로).
     */
    @Transactional(readOnly = true)
    public UserSummaryPage listUsers(int page, int size) {
        if (page < 0 || size < 1 || size > MAX_PAGE_SIZE) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR,
                    "page는 0 이상, size는 1~" + MAX_PAGE_SIZE + "이어야 합니다.");
        }
        long total = userRepository.countByRole(Role.OPERATOR);
        List<UserSummary> items = userRepository.findSummariesByRole(Role.OPERATOR, size, (long) page * size);
        return new UserSummaryPage(items, page, size, total);
    }

    /** 목록 한 페이지. totalPages = ceil(totalElements / size), 0건이면 0. */
    public record UserSummaryPage(List<UserSummary> items, int page, int size, long totalElements) {

        public long totalPages() {
            return (totalElements + size - 1) / size;
        }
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
        NewUser newUser = new NewUser(employeeNo, passwordEncoder.encode(rawPassword), name, Role.OPERATOR, adminId);
        return userRepository.insertIfAbsent(newUser)
                .orElseThrow(() -> new BusinessException(ErrorCode.USER_ALREADY_EXISTS));
    }

    /**
     * USER 계정에만 적용한다. ADMIN(= 요청한 관리자 자신)은 바꿀 수 없다. 같은 값이면 그대로 돌려준다.
     * 비활성화하면 UserDeactivatedEvent를 발행한다. 기존 세션 회수는 커밋된 뒤에만 일어난다(롤백·실패면 없음).
     * 이미 비활성인 계정을 다시 비활성화해도 발행한다(남은 세션이 있으면 그것도 끊는다).
     */
    @Transactional
    public User changeActive(long adminId, String employeeNo, boolean active) {
        User target = userRepository.findByEmployeeNo(employeeNo)
                .orElseThrow(() -> new BusinessException(ErrorCode.USER_NOT_FOUND));
        if (target.role() != Role.OPERATOR) {
            throw new BusinessException(ErrorCode.ADMIN_OPERATION_NOT_ALLOWED);
        }
        // SQL에서도 role = 'OPERATOR' 조건을 한 번 더 건다(동시 변경 대비).
        User updated = userRepository.updateActiveOfOperator(target.id(), active, adminId)
                .orElseThrow(() -> new BusinessException(ErrorCode.USER_NOT_FOUND));
        if (!updated.active()) {
            events.publishEvent(new UserDeactivatedEvent(updated.id()));
        }
        return updated;
    }
}
