package com.sfaas3.team3.alert.domain;

/**
 * alert_event 이력 종류. 1초마다 바뀌는 여유 초는 이력에 남기지 않는다 (decision D-058).
 */
public enum AlertEventType {
    OPENED,
    /** 단계가 바뀜 (WARNING ↔ CRITICAL) */
    LEVEL_CHANGED,
    /** 확인한 경보가 CRITICAL로 올라가 다시 OPEN이 됨 */
    REOPENED,
    ACKED,
    CLEARED;

    /** 바뀌기 전과 뒤를 보고 이력 종류를 고른다. 이력으로 남길 변화가 아니면 null */
    public static AlertEventType of(Alert before, Alert after) {
        if (before == null) {
            return OPENED;
        }
        if (after.status() == AlertStatus.CLEARED) {
            return CLEARED;
        }
        if (before.status() == AlertStatus.ACKED && after.status() == AlertStatus.OPEN) {
            return REOPENED;
        }
        if (before.status() != AlertStatus.ACKED && after.status() == AlertStatus.ACKED) {
            return ACKED;
        }
        return before.level() != after.level() ? LEVEL_CHANGED : null;
    }
}
