package com.sfaas3.team3.user.controller;

import com.sfaas3.team3.auth.domain.LoginUser;
import com.sfaas3.team3.common.exception.BusinessException;
import com.sfaas3.team3.common.exception.ErrorCode;
import com.sfaas3.team3.user.domain.EmployeeNumber;
import com.sfaas3.team3.user.domain.User;
import com.sfaas3.team3.user.dto.CreateUserRequest;
import com.sfaas3.team3.user.dto.UpdateActiveRequest;
import com.sfaas3.team3.user.dto.UserListResponse;
import com.sfaas3.team3.user.dto.UserResponse;
import com.sfaas3.team3.user.service.UserService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 최상위 관리자의 관제 요원(OPERATOR) 계정 관리(interface.md §4 `/api/users`). SecurityConfig에서 ADMIN만 허용한다.
 * 요청·응답 JSON은 snake_case. 경로의 사번은 내부 id 대신 쓰는 식별자(앞자리 0 보존 문자열).
 * ADMIN 추가·역할 변경 API는 의도적으로 없다.
 */
@RestController
@RequestMapping("/api/users")
public class UserController {

    private final UserService userService;

    public UserController(UserService userService) {
        this.userService = userService;
    }

    /** 관제 요원 계정 목록 {items, total}(활성·비활성 모두, 사번 오름차순). page는 0부터, size 기본 20·최대 100. */
    @GetMapping
    public UserListResponse list(
            @RequestParam(defaultValue = "0") @Min(value = 0, message = "page는 0 이상이어야 합니다.") int page,
            @RequestParam(defaultValue = "" + UserService.DEFAULT_PAGE_SIZE)
            @Min(value = 1, message = "size는 1 이상이어야 합니다.")
            @Max(value = UserService.MAX_PAGE_SIZE, message = "size는 100 이하여야 합니다.") int size) {
        return UserListResponse.from(userService.listUsers(page, size));
    }

    @PostMapping
    public ResponseEntity<UserResponse> create(@Valid @RequestBody CreateUserRequest request,
            @AuthenticationPrincipal LoginUser admin) {
        User created = userService.createUser(adminId(admin), request.employeeNo(), request.name().strip(),
                request.password());
        return ResponseEntity.status(HttpStatus.CREATED).body(UserResponse.from(created));
    }

    /** 활성 상태 변경(비활성화하면 그 사용자의 세션을 회수). 역할 변경은 받지 않는다: ADMIN은 정확히 1명. */
    @PatchMapping("/{employeeNo}")
    public UserResponse changeActive(
            @PathVariable @Pattern(regexp = EmployeeNumber.REGEX, message = "사번은 8자리 숫자여야 합니다.")
            String employeeNo,
            @Valid @RequestBody UpdateActiveRequest request,
            @AuthenticationPrincipal LoginUser admin) {
        return UserResponse.from(userService.changeActive(adminId(admin), employeeNo, request.active()));
    }

    private static long adminId(LoginUser admin) {
        if (admin == null) {
            throw new BusinessException(ErrorCode.UNAUTHENTICATED);
        }
        return admin.id();
    }
}
