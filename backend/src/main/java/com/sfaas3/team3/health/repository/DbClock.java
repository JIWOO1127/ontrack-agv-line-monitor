package com.sfaas3.team3.health.repository;

import java.time.OffsetDateTime;

/**
 * DB에 접속해서 DB 서버의 현재 시각을 읽는다.
 * 인터페이스로 둔 이유: 테스트에서 DB 없이 가짜 구현으로 바꾸기 위해서 (AGENTS.md §5).
 */
public interface DbClock {

    OffsetDateTime now();
}
