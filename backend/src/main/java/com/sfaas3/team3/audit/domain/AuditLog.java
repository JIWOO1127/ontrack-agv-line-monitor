package com.sfaas3.team3.audit.domain;

import java.time.Instant;

/** 커밋된 기준정보 변경의 메타데이터. 시트 데이터나 파일은 읽지 않는다. */
public record AuditLog(Long actorId, Instant occurredAt, String action, String target, long version) {
}
