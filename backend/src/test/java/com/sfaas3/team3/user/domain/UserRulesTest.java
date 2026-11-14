package com.sfaas3.team3.user.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.OffsetDateTime;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class UserRulesTest {

    @ParameterizedTest
    @ValueSource(strings = {"00000001", "12345678", "99999999"})
    void 사번은_8자리_숫자_문자열이면_유효(String employeeNo) {
        assertThat(EmployeeNumber.isValid(employeeNo)).isTrue();
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"1234567", "123456789", "1234567a", " 1234567", "12345678 ", "１２３４５６７８", "١٢٣٤٥٦٧٨", "-1234567"})
    void 사번이_8자리_ASCII_숫자가_아니면_무효(String employeeNo) {
        assertThat(EmployeeNumber.isValid(employeeNo)).isFalse();
    }

    @Test
    void 사번_마스킹은_끝_2자리만_보인다() {
        assertThat(EmployeeNumber.mask("00000001")).isEqualTo("******01");
    }

    @ParameterizedTest
    @ValueSource(strings = {"admin1234", "user1234", "a1", "1a", "Passw0rd!"})
    void 비밀번호는_영문과_숫자를_각각_하나_이상_포함하면_유효(String password) {
        assertThat(PasswordPolicy.isValid(password)).isTrue();
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"abcdefgh", "12345678", "!!!!!!!!", "비밀번호1234", "        "})
    void 비밀번호가_영문_숫자_조건을_만족하지_않으면_무효(String password) {
        assertThat(PasswordPolicy.isValid(password)).isFalse();
    }

    @Test
    void 비밀번호가_BCrypt_한계_72바이트를_넘으면_무효() {
        assertThat(PasswordPolicy.isValid("a1" + "x".repeat(70))).isTrue();   // 72바이트
        assertThat(PasswordPolicy.isValid("a1" + "x".repeat(71))).isFalse();  // 73바이트
        assertThat(PasswordPolicy.isValid("a1" + "가".repeat(24))).isFalse(); // 2 + 72바이트
    }

    @Test
    void User_toString에_비밀번호_해시가_없다() {
        User user = new User(1L, "00000001", "$2a$10$secret-hash", "관리자", Role.ADMIN, true,
                null, OffsetDateTime.now(), null, OffsetDateTime.now(), null);

        assertThat(user.toString()).doesNotContain("$2a$10$secret-hash");
        assertThat(user.isAdmin()).isTrue();
    }
}
