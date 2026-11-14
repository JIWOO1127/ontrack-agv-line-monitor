package com.sfaas3.team3.auth.domain;

import com.sfaas3.team3.user.domain.EmployeeNumber;
import com.sfaas3.team3.user.domain.Role;
import java.io.Serializable;

/**
 * 세션에 저장하는 로그인 사용자(Spring Security principal). 비밀번호 관련 값은 없다.
 * 세션에 저장되므로 Serializable.
 */
public record LoginUser(long id, String employeeNo, String name, Role role) implements Serializable {

    public String authority() {
        return "ROLE_" + role.name();
    }

    @Override
    public String toString() {
        return "LoginUser[id=" + id + ", employeeNo=" + EmployeeNumber.mask(employeeNo) + ", role=" + role + "]";
    }
}
