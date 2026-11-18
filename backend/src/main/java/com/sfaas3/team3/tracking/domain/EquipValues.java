package com.sfaas3.team3.tracking.domain;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 설비의 마지막 값 (`equip/{id}/data`, 계약 3.2, T3-47). DB에 저장하지 않고 메모리에 마지막 것만 둔다.
 *
 * @param values 받은 values 그대로. 키는 설비마다 다르다. 값은 숫자·참거짓·글자(검사 통과)
 * @param ts     그 data 메시지의 ts
 */
public record EquipValues(String equipId, Map<String, Object> values, Instant ts, Instant receivedAt) {

    public EquipValues {
        // Map.copyOf는 순서를 지키지 않는다. 보낸 순서대로 화면에 보이도록 LinkedHashMap 복사본을 읽기 전용으로 둔다
        values = Collections.unmodifiableMap(new LinkedHashMap<>(values));
    }
}
