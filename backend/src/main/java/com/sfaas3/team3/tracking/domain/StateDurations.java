package com.sfaas3.team3.tracking.domain;

import java.time.Duration;
import java.util.EnumMap;
import java.util.Map;
import java.util.OptionalDouble;

/**
 * 설비의 상태별 누적 시간과 가동률. 바뀌지 않는 값이다.
 * 가동률 숫자만 두지 않고 누적 시간을 함께 두어, 가동률 정의가 바뀌어도 다시 계산할 수 있다 (decision D-024).
 * 시간은 M8이 받은 시각(Clock) 기준이다.
 */
public record StateDurations(Map<EquipState, Duration> totals) {

    public StateDurations {
        totals = Map.copyOf(totals);
    }

    public static StateDurations empty() {
        return new StateDurations(Map.of());
    }

    public Duration of(EquipState state) {
        return totals.getOrDefault(state, Duration.ZERO);
    }

    public StateDurations plus(EquipState state, Duration duration) {
        Map<EquipState, Duration> next = new EnumMap<>(EquipState.class);
        next.putAll(totals);
        next.merge(state, duration, Duration::plus);
        return new StateDurations(next);
    }

    /**
     * 가동률 = RUN / (RUN + IDLE + STOP + FAULT).
     * COMM_LOST는 실제 상태를 모르므로 분모에서 뺀다. 상태를 아는 시간이 0이면 비어 있다.
     * 계획 정지(휴식 시간) 처리는 11/17 현업 피드백에서 확인 필요 (D-024).
     */
    public OptionalDouble utilization() {
        Duration known = of(EquipState.RUN)
                .plus(of(EquipState.IDLE))
                .plus(of(EquipState.STOP))
                .plus(of(EquipState.FAULT));
        if (known.isZero()) {
            return OptionalDouble.empty();
        }
        return OptionalDouble.of((double) of(EquipState.RUN).toMillis() / known.toMillis());
    }
}
