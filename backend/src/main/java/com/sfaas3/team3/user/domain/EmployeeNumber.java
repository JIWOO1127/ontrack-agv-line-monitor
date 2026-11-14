package com.sfaas3.team3.user.domain;

import java.util.regex.Pattern;

/**
 * 사번 규칙: 정확히 8자리 ASCII 숫자 문자열. 앞자리 0을 지키기 위해 숫자 타입으로 바꾸지 않는다.
 */
public final class EmployeeNumber {

    /** Bean Validation(@Pattern)에서도 쓰는 정규식. [0-9]로 써서 전각·아랍 숫자를 막는다. */
    public static final String REGEX = "^[0-9]{8}$";

    private static final Pattern PATTERN = Pattern.compile(REGEX);

    private EmployeeNumber() {
    }

    public static boolean isValid(String employeeNo) {
        return employeeNo != null && PATTERN.matcher(employeeNo).matches();
    }

    /** 로그용. 끝 2자리만 남긴다(예: ******01). */
    public static String mask(String employeeNo) {
        if (employeeNo == null || employeeNo.length() <= 2) {
            return "********";
        }
        return "*".repeat(employeeNo.length() - 2) + employeeNo.substring(employeeNo.length() - 2);
    }
}
