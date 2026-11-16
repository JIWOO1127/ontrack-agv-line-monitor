package com.sfaas3.team3.tracking.service;

import java.time.Duration;

/**
 * 이미 본 메시지 키를 기억한다. QoS 1은 같은 메시지를 두 번 보낼 수 있다(인터페이스 계약 1장).
 * 지금 구현은 서버 메모리(InMemoryDuplicateFilter). OnTrack을 여러 대 띄우면 Redis(SET NX EX)로 바꾼다 (decision D-049).
 * 차량 이벤트는 DB의 msg_id UNIQUE가 마지막 방어선이다.
 */
public interface DuplicateFilter {

    /**
     * 확인과 기록을 한 번에 한다(나눠서 하면 두 스레드가 둘 다 "처음"이라고 볼 수 있다).
     *
     * @param ttl 이 시간 동안 기억한다. 지나면 처음 보는 키로 다시 받는다
     * @return 처음 보는 키(또는 기억이 끝난 키)면 기억하고 true. 기억 중인 키면 false
     */
    boolean firstTime(String key, Duration ttl);
}
