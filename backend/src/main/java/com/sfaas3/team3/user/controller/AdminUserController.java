package com.sfaas3.team3.user.controller;

import com.sfaas3.team3.auth.domain.LoginUser;
import com.sfaas3.team3.common.exception.BusinessException;
import com.sfaas3.team3.common.exception.ErrorCode;
import com.sfaas3.team3.user.domain.EmployeeNumber;
import com.sfaas3.team3.user.domain.User;
import com.sfaas3.team3.user.dto.CreateUserRequest;
import com.sfaas3.team3.user.dto.UpdateActiveRequest;
import com.sfaas3.team3.user.dto.UserResponse;
import com.sfaas3.team3.user.service.UserService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 최상위 관리자의 일반 사용자 관리. /api/admin/** 은 SecurityConfig에서 ADMIN만 허용한다.
 * ADMIN 추가·역할 변경 API는 의도적으로 없다.
 */
@RestController
@RequestMapping("/api/admin/users")
public class AdminUserController {

    private final UserService userService;

    public AdminUserController(UserService userService) {
        this.userService = userService;
    }

    @PostMapping
    public ResponseEntity<UserResponse> create(@Valid @RequestBody CreateUserRequest request,
            @AuthenticationPrincipal LoginUser admin) {
        User created = userService.createUser(adminId(admin), request.employeeNo(), request.name().strip(),
                request.password());
        return ResponseEntity.status(HttpStatus.CREATED).body(UserResponse.from(created));
    }

    @PatchMapping("/{employeeNo}/active")
    public UserResponse changeActive(
            @PathVariable @Pattern(regexp = EmployeeNumber.REGEX, message = "사번은 8자리 숫자여야 합니다.")
            String employeeNo,
            @Valid @RequestBody UpdateActiveRequest request,
            @AuthenticationPrincipal LoginUser admin) {
        return UserResponse.from(userService.changeActive(adminId(admin), employeeNo, request.active()));
    }

    private static long adminId(LoginUser admin) {
        if (admin == null) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }
        return admin.id();
    }
}
