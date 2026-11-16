package com.sfaas3.team3.tracking.domain;

import java.time.Duration;
import java.time.Instant;

/**
 * 설비 한 대의 현재 상태. 바뀌지 않는 값이고, 바뀔 때마다 새로 만들어 Map에 넣는다.
 *
 * @param lastTs         마지막 메시지의 ts (보낸 쪽 시각)
 * @param lastReceivedAt 마지막으로 받은 시각 (M8 시각). 통신 끊김 판정에 쓴다
 * @param stateSince     지금 상태가 시작된 시각 (M8 시각)
 * @param closed         끝난 상태 구간들의 누적 시간. 지금 진행 중인 구간은 들어 있지 않다
 */
public record EquipmentState(
        String equipId,
        EquipState state,
        String currentBodyNo,
        String alarmCode,
        Instant lastTs,
        Instant lastReceivedAt,
        Instant stateSince,
        StateDurations closed) {

    /** 처음 받은 상태 */
    public static EquipmentState first(String equipId, EquipState state, String currentBodyNo, String alarmCode,
                                Instant ts, Instant receivedAt) {
        return new EquipmentState(equipId, state, currentBodyNo, alarmCode, ts, receivedAt,
                receivedAt, StateDurations.empty());
    }

    /** 새 메시지를 받음. 상태가 바뀌었으면 지금까지의 구간을 닫고 새 구간을 시작한다. */
    public EquipmentState received(EquipState newState, String currentBodyNo, String alarmCode,
                            Instant ts, Instant receivedAt) {
        if (newState == state) {
            return new EquipmentState(equipId, state, currentBodyNo, alarmCode, ts, receivedAt, stateSince, closed);
        }
        return new EquipmentState(equipId, newState, currentBodyNo, alarmCode, ts, receivedAt,
                receivedAt, closed.plus(state, Duration.between(stateSince, receivedAt)));
    }

    public EquipmentState commLost(Instant now) {
        return new EquipmentState(equipId, EquipState.COMM_LOST, currentBodyNo, alarmCode, lastTs, lastReceivedAt,
                now, closed.plus(state, Duration.between(stateSince, now)));
    }

    /** now 시점의 상태별 누적 시간 (진행 중인 구간 포함) */
    public StateDurations durationsAt(Instant now) {
        return closed.plus(state, Duration.between(stateSince, now));
    }
}
