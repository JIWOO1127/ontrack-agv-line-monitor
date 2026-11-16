package com.sfaas3.team3.tracking.service;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 이미 본 메시지 키를 기억한다. QoS 1은 같은 메시지를 두 번 보낼 수 있다(인터페이스 계약 1장).
 * 메모리에만 두므로 재시작하면 비워진다. 3단계에서 DB의 msg_id UNIQUE가 마지막 방어선이 된다.
 */
class DuplicateFilter {

    private final Set<String> seen = ConcurrentHashMap.newKeySet();

    /** 처음 보는 키면 기억하고 true. 이미 본 키면 false. */
    boolean firstTime(String key) {
        return seen.add(key); // Set.add는 이미 있으면 false를 돌려준다
    }
}
