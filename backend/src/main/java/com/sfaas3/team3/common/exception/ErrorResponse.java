package com.sfaas3.team3.common.exception;

/**
 * 모든 오류 응답의 공통 형식 (AGENTS.md §5 "예외").
 * code: 프로그램이 구분하는 값(예: UNAUTHORIZED), message: 사람이 읽는 설명.
 * 비밀번호, 내부 예외 메시지, 스택 트레이스는 넣지 않는다.
 */
public record ErrorResponse(String code, String message) {
}
