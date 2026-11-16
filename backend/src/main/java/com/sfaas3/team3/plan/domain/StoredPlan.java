package com.sfaas3.team3.plan.domain;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;

/**
 * DB에 저장된 계획 1건. 행 수와 qty 합계는 계획 행 표에서 센다(따로 저장하지 않아 어긋나지 않는다).
 *
 * @param createdAt  최초 업로드 시각. 같은 파일을 다시 올려도 바뀌지 않는다
 * @param releasedAt 발행 시각. 발행 전이면 null
 */
public record StoredPlan(long id, String planId, int version, PlanStatus status, String fileHash, int rowCount,
        long totalQty, Instant createdAt, Instant releasedAt) {

    private static final ZoneId KST = ZoneId.of("Asia/Seoul");

    /** 발행할 때 planned_start(HH:mm:ss)에 붙이는 날짜: 최초 업로드 시각의 KST 날짜 (UTC 날짜가 아니다) */
    public LocalDate uploadDateKst() {
        return createdAt.atZone(KST).toLocalDate();
    }

    /**
     * plan/released의 msg_id. 같은 계획·같은 버전·같은 파일이면 항상 같다(이름 기반 UUID).
     * 그래서 PUBACK 시간 초과 뒤 다시 발행해도 받는 쪽은 msg_id 중복으로 두 번째를 무시한다 (docs/design/plan-release.md §3).
     */
    public UUID releaseMsgId() {
        return UUID.nameUUIDFromBytes(("ontrack/v1/plan/released|" + planId + "|" + version + "|" + fileHash)
                .getBytes(StandardCharsets.UTF_8));
    }
}
