package com.sfaas3.team3.alert.dto;

import com.sfaas3.team3.alert.domain.Alert;
import com.sfaas3.team3.alert.domain.AlertNote;
import com.sfaas3.team3.alert.domain.MarginCalc;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * 경보·권고 한 건. 목록 항목 = 상세 = 확인 응답 = /topic/alerts 메시지 (docs/api/alerts.md).
 * 시각은 +09:00, 무한대 값은 null.
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record AlertResponse(
        long id,
        String type,
        String level,
        String status,
        String target,
        String targetKind,
        Integer marginS,
        String marginState, // NUMBER, CANNOT_CLEAR(위험), NO_RISK(안전). 기본 경보는 null (decision D-062)
        CalcResponse calc,
        List<NoteResponse> causes,
        List<NoteResponse> actions,
        OffsetDateTime openedAt,
        OffsetDateTime updatedAt,
        String ackedBy,
        OffsetDateTime ackedAt,
        OffsetDateTime clearedAt,
        OffsetDateTime sinceAt) { // AGV_STALLED의 멈춤 시작 시각(화면 경과 시간용, T3-75). 다른 종류는 null

    private static final ZoneId KST = ZoneId.of("Asia/Seoul");

    /**
     * 정지 권고 계산 값(초, 반올림). 무한대는 null.
     * tFullS = 입고 차단 시점(여유 계산에 씀), tBfFullS = BF가 꽉 차는 시점(표시용, T3-87). 저장하지 않고 계산한다.
     */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record CalcResponse(int bfOccupied, int bfCapacity, Long taktS, Long tNextS, Long tFullS, Long tClearS,
                               Long etaAgvS, Long etaCellS, Long tBfFullS) {

        static CalcResponse from(MarginCalc c) {
            return c == null ? null : new CalcResponse(c.bfOccupied(), c.bfCapacity(), seconds(c.takt()),
                    seconds(c.tNext()), seconds(c.tFull()), seconds(c.tClear()), seconds(c.etaAgv()),
                    seconds(c.etaCell()), seconds(c.tBfFull()));
        }

        private static Long seconds(double value) {
            return Double.isInfinite(value) ? null : Math.round(value);
        }
    }

    public record NoteResponse(String code, String message) {

        static List<NoteResponse> from(List<AlertNote> notes) {
            return notes.stream().map(n -> new NoteResponse(n.code(), n.message())).toList();
        }
    }

    public static AlertResponse from(Alert a) {
        return new AlertResponse(a.id(), a.type().name(), a.level().name(), a.status().name(), a.target(),
                a.targetKind().name(), a.marginS(), a.calc() == null ? null : a.calc().state().name(),
                CalcResponse.from(a.calc()), NoteResponse.from(a.causes()),
                NoteResponse.from(a.actions()), kst(a.openedAt()), kst(a.updatedAt()), a.ackedBy(), kst(a.ackedAt()),
                kst(a.clearedAt()), kst(a.sinceAt()));
    }

    private static OffsetDateTime kst(Instant instant) {
        return instant == null ? null : instant.atZone(KST).toOffsetDateTime();
    }
}
