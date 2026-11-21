package com.sfaas3.team3.alert.domain;

import java.time.Instant;
import java.util.List;

/**
 * 경보·권고 한 건. 바뀌지 않는 값이고, 바꿀 때는 새로 만든다. alert 표 1행과 같다.
 * 같은 종류·대상(key)은 열린 것이 하나뿐이다 (decision D-058).
 *
 * @param id       DB 번호. 저장하기 전에는 null
 * @param marginS  정지 권고 여유(초, 내림). 무한대·기본 경보는 null
 * @param calc     정지 권고 계산 값. 기본 경보는 null
 * @param sinceAt  상태가 시작된 시각. AGV_STALLED는 멈춤 시작 시각(화면이 경과 시간을 계산, T3-75). 다른 종류는 null
 */
public record Alert(
        Long id,
        AlertType type,
        TargetKind targetKind,
        String target,
        AlertLevel level,
        AlertStatus status,
        Integer marginS,
        MarginCalc calc,
        List<AlertNote> causes,
        List<AlertNote> actions,
        Instant openedAt,
        Instant updatedAt,
        String ackedBy,
        Instant ackedAt,
        Instant clearedAt,
        Instant sinceAt) {

    public Alert {
        causes = List.copyOf(causes);
        actions = List.copyOf(actions);
    }

    /** 같은 종류·대상이면 같은 경보 (열린 것은 하나뿐) */
    public record Key(AlertType type, TargetKind targetKind, String target) {
    }

    public Key key() {
        return new Key(type, targetKind, target);
    }

    public static Alert open(Key key, AlertLevel level, Integer marginS, MarginCalc calc,
                             List<AlertNote> causes, List<AlertNote> actions, Instant now) {
        return new Alert(null, key.type(), key.targetKind(), key.target(), level, AlertStatus.OPEN, marginS, calc,
                causes, actions, now, now, null, null, null, null);
    }

    /** 시작 시각이 있는 기본 경보(AGV_STALLED, T3-75). 여유·계산 값은 없다 */
    public static Alert open(Key key, AlertLevel level, List<AlertNote> causes, List<AlertNote> actions,
                             Instant sinceAt, Instant now) {
        return new Alert(null, key.type(), key.targetKind(), key.target(), level, AlertStatus.OPEN, null, null,
                causes, actions, now, now, null, null, null, sinceAt);
    }

    public boolean active() {
        return status != AlertStatus.CLEARED;
    }

    public Alert withId(long newId) {
        return new Alert(newId, type, targetKind, target, level, status, marginS, calc, causes, actions,
                openedAt, updatedAt, ackedBy, ackedAt, clearedAt, sinceAt);
    }

    /**
     * 단계·여유·원인을 바꾼다. 확인한 경보가 CRITICAL로 올라가면 다시 OPEN으로 돌리고 확인 기록을 비운다(다시 확인 필요).
     * 바뀐 것이 없으면 this를 그대로 돌려준다(보낼 것이 없다는 뜻).
     */
    public Alert update(AlertLevel newLevel, Integer newMargin, MarginCalc newCalc, List<AlertNote> newCauses,
                        List<AlertNote> newActions, Instant now) {
        boolean escalated = status == AlertStatus.ACKED && level == AlertLevel.WARNING
                && newLevel == AlertLevel.CRITICAL;
        // 여유 상태도 비교한다: margin_s가 둘 다 null이어도 CANNOT_CLEAR(위험) → NO_RISK(안전)는 바뀐 것이다 (D-062)
        boolean same = newLevel == level && java.util.Objects.equals(newMargin, marginS)
                && stateOf(newCalc) == stateOf(calc)
                // 결정 원인·가장 위험했던 순간만 바뀌어도 저장한다: 원인별 집계가 이 값을 쓴다 (T3-100)
                && causeOf(newCalc) == causeOf(calc) && java.util.Objects.equals(worstOf(newCalc), worstOf(calc))
                && newCauses.equals(causes) && newActions.equals(actions);
        if (same && !escalated) {
            return this;
        }
        return new Alert(id, type, targetKind, target, newLevel, escalated ? AlertStatus.OPEN : status,
                newMargin, newCalc, newCauses, newActions, openedAt, now,
                escalated ? null : ackedBy, escalated ? null : ackedAt, null, sinceAt); // 시작 시각은 열린 동안 그대로
    }

    /** 기본 경보는 계산 값이 없어 null */
    private static MarginState stateOf(MarginCalc c) {
        return c == null ? null : c.state();
    }

    private static LineStopCause causeOf(MarginCalc c) {
        return c == null ? null : c.primaryCause();
    }

    private static WorstMoment worstOf(MarginCalc c) {
        return c == null ? null : c.worst();
    }

    public Alert acknowledge(String employeeNo, Instant now) {
        return new Alert(id, type, targetKind, target, level, AlertStatus.ACKED, marginS, calc, causes, actions,
                openedAt, now, employeeNo, now, null, sinceAt);
    }

    public Alert clear(Instant now) {
        return new Alert(id, type, targetKind, target, level, AlertStatus.CLEARED, marginS, calc, causes, actions,
                openedAt, now, ackedBy, ackedAt, now, sinceAt);
    }
}
