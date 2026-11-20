package com.sfaas3.team3.alert.domain;

/**
 * 정지 권고 여유의 상태 (decision D-062, T3-87 4번). margin_s가 null인 경우를 나눈다.
 * - NUMBER: 여유가 숫자다(margin_s에 값이 있음)
 * - CANNOT_CLEAR: T_clear가 무한대이고 확정이다. 목적 셀을 모두 못 쓰거나, 차체 AGV가 모두 확실히 못 온다
 *   (작업 중·진행 없음·충전 필요). BF를 비울 수 없다. 위험
 * - NO_RISK: T_full이 무한대. 메인 라인에 차가 없어 BF가 찰 일이 없다. 안전
 * - UNKNOWN: T_clear가 무한대인데 AGV 쪽에 모르는 것(통신 끊김·받은 적 없음·작업 여부 모름·위치 모름·
 *   BF 픽업 담당 ETA 무효)이 섞여 판정을 확정할 수 없다. 화면은 "관리자 확인 필요"로 보인다
 */
public enum MarginState {
    NUMBER,
    CANNOT_CLEAR,
    NO_RISK,
    UNKNOWN
}
