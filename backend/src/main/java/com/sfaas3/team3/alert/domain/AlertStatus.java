package com.sfaas3.team3.alert.domain;

/** OPEN 열림 → ACKED 확인함(원인은 남아 있음) → CLEARED 해제됨. 해제는 OPEN·ACKED 어느 쪽에서도 된다 */
public enum AlertStatus {
    OPEN,
    ACKED,
    CLEARED
}
