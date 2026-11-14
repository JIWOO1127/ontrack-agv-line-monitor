package com.sfaas3.team3.user.domain;

import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

/**
 * 비밀번호 규칙: 영문(A-Z, a-z)과 숫자(0-9)를 각각 하나 이상 포함한다.
 * BCrypt는 72바이트까지만 쓰므로(초과 시 Spring Security가 거부) UTF-8 72바이트를 넘지 않게 한다.
 * 최소 길이는 요구사항에 없어 정하지 않았다(팀 결정 필요).
 */
public final class PasswordPolicy {

    /** Bean Validation(@Pattern)에서도 쓰는 정규식. */
    public static final String REGEX = "^(?=.*[A-Za-z])(?=.*[0-9]).+$";

    public static final int MAX_BYTES = 72;

    private static final Pattern PATTERN = Pattern.compile(REGEX);

    private PasswordPolicy() {
    }

    public static boolean isValid(String password) {
        return password != null
                && PATTERN.matcher(password).matches()
                && password.getBytes(StandardCharsets.UTF_8).length <= MAX_BYTES;
    }
}
