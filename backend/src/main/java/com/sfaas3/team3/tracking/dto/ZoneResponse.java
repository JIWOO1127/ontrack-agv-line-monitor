package com.sfaas3.team3.tracking.dto;

import com.sfaas3.team3.tracking.domain.LineState;
import java.time.OffsetDateTime;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * 메인 라인·BF 구역 1개. 목록 항목 = /topic/zones 메시지 (docs/api/tracking.md).
 *
 * @param state    RUN, STOP, BLOCKED, COMM_LOST. 메시지를 받은 적 없으면 null
 * @param occupied 보낸 값 그대로. 계약상 BF만 의미가 있고, 메인 라인은 안 보내면 null
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record ZoneResponse(
        String zoneId,
        String state,
        Integer occupied,
        Integer capacity,
        String stopReason,
        OffsetDateTime lastTs,
        OffsetDateTime lastReceivedAt) {

    public static ZoneResponse from(LineState s) {
        return new ZoneResponse(s.zoneId(), s.state().name(), s.occupied(), s.capacity(), s.stopReason(),
                KstTime.of(s.lastTs()), KstTime.of(s.lastReceivedAt()));
    }

    public static ZoneResponse unknown(String zoneId) {
        return new ZoneResponse(zoneId, null, null, null, null, null, null);
    }
}
