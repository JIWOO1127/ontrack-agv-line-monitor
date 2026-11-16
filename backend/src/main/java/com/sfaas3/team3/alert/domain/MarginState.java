package com.sfaas3.team3.alert.domain;

/**
 * 정지 권고 여유의 상태 (decision D-062). margin_s가 null인 두 경우를 나눈다.
 * - NUMBER: 여유가 숫자다(margin_s에 값이 있음)
 * - CANNOT_CLEAR: T_clear가 무한대. 쉬는 차체 AGV가 없거나 목적 셀을 못 써서 BF를 비울 수 없다. 위험
 * - NO_RISK: T_full이 무한대. 메인 라인에 차가 없어 BF가 찰 일이 없다. 안전
 */
public enum MarginState {
    NUMBER,
    CANNOT_CLEAR,
    NO_RISK
}
