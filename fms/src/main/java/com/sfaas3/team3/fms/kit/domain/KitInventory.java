package com.sfaas3.team3.fms.kit.domain;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * 셀·키트별 현재 재고. 순수 Java, 단일 writer 가정(호출 측이 직렬화).
 *
 * <p>재고는 이벤트가 알려 준 `stock`(사용·보충한 뒤의 잔량)을 그대로 둔다. 다시 계산하지 않는다.
 * 같은 키 `(구역, 키트)` 에서 더 늦은 `ts` 만 반영한다(늦게 도착한 옛 이벤트로 되돌아가지 않는다).
 * 같은 `ts` 면 먼저 받은 것을 둔다.
 */
public final class KitInventory {
    private record Entry(int stock, Instant ts) {}

    private final Map<String, Entry> entries = new HashMap<>();

    /** @return 현재 값을 바꿨으면 true */
    public boolean update(String zone, String kitCode, int stock, Instant ts) {
        String key = key(zone, kitCode);
        Entry old = entries.get(key);
        if (old != null && !ts.isAfter(old.ts())) {
            return false;
        }
        entries.put(key, new Entry(stock, ts));
        return true;
    }

    public Optional<Integer> stock(String zone, String kitCode) {
        Entry e = entries.get(key(zone, kitCode));
        return e == null ? Optional.empty() : Optional.of(e.stock());
    }

    private static String key(String zone, String kitCode) {
        return zone + "|" + kitCode;
    }
}
