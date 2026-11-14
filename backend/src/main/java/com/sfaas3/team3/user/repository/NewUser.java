package com.sfaas3.team3.user.repository;

import com.sfaas3.team3.user.domain.EmployeeNumber;
import com.sfaas3.team3.user.domain.Role;

/** users 테이블에 넣을 값. passwordHash는 이미 BCrypt로 바꾼 값이다. createdBy는 bootstrap이면 null. */
public record NewUser(String employeeNo, String passwordHash, String name, Role role, Long createdBy) {

    @Override
    public String toString() {
        return "NewUser[employeeNo=" + EmployeeNumber.mask(employeeNo) + ", role=" + role + "]";
    }
}
