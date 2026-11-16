package com.sfaas3.team3.user.domain;

/**
 * 역할은 두 개뿐이다(interface.md §5, 11/16 결정). ADMIN은 OPERATOR 권한을 모두 가지며 시스템에 정확히 1명(최상위 관리자).
 * OPERATOR = 관제 요원. 예전 이름 USER에서 바꿨다(DB 값도 'OPERATOR').
 */
public enum Role {
    ADMIN,
    OPERATOR
}
