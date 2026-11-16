package com.sfaas3.team3.user.domain;

/**
 * 관리자가 USER를 비활성화했다(이미 비활성이었던 경우 포함).
 * UserService가 트랜잭션 안에서 발행하고, 받는 쪽(auth의 세션 회수)은 커밋이 끝난 뒤에만 처리한다.
 */
public record UserDeactivatedEvent(long userId) {
}
