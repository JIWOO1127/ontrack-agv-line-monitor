package com.sfaas3.team3.alert.dto;

import com.sfaas3.team3.alert.domain.LineMarginSample;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * 여유시간 이력 1행 (GET /api/line-margins, docs/api/line-margins.md, T3-100). 시각은 +09:00, 무한대는 null.
 * at은 5초 칸의 시작 시각(실제 계산 시각과 최대 1초 차이).
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record LineMarginResponse(OffsetDateTime at, Integer marginS, String marginState, String level,
                                 String primaryCause, Integer tFullS, Integer tClearS, Integer etaAgvS,
                                 Integer etaCellS, int bfOccupied) {

    private static final ZoneId KST = ZoneId.of("Asia/Seoul");

    public static LineMarginResponse from(LineMarginSample s) {
        return new LineMarginResponse(s.at().atZone(KST).toOffsetDateTime(), s.marginS(), s.marginState().name(),
                s.level() == null ? null : s.level().name(), s.primaryCause() == null ? null : s.primaryCause().name(),
                s.tFullS(), s.tClearS(), s.etaAgvS(), s.etaCellS(), s.bfOccupied());
    }
}
