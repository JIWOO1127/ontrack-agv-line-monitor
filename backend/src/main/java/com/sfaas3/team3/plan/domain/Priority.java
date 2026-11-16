package com.sfaas3.team3.plan.domain;

import java.util.Optional;

/**
 * 계획 행 우선순위 (interface.md §4, docs/api/plans.md §2.2).
 * CSV는 보통·긴급만 받고, MQTT plan/released에는 JSON 숫자 0·1로 보낸다. DB에는 이름(NORMAL·URGENT)을 저장한다.
 */
public enum Priority {
    NORMAL("보통", 0),
    URGENT("긴급", 1);

    private final String csvValue;
    private final int mqttValue;

    Priority(String csvValue, int mqttValue) {
        this.csvValue = csvValue;
        this.mqttValue = mqttValue;
    }

    /** CSV 칸 값 → 우선순위. 빈 값·그 밖의 값은 비어 있다(기본값으로 바꾸지 않는다). */
    public static Optional<Priority> fromCsv(String value) {
        for (Priority p : values()) {
            if (p.csvValue.equals(value)) {
                return Optional.of(p);
            }
        }
        return Optional.empty();
    }

    public String csvValue() {
        return csvValue;
    }

    public int mqttValue() {
        return mqttValue;
    }
}
