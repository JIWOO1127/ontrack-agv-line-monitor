package com.sfaas3.team3.tracking.service;

import com.sfaas3.team3.tracking.domain.KitEvent;
import com.sfaas3.team3.tracking.domain.KitPolicy;
import com.sfaas3.team3.tracking.domain.KitStock;
import com.sfaas3.team3.tracking.domain.MasterData;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 셀 키트 재고의 현재값 (T3-64). 키 = (zone_id, kit_code). 값은 그 셀·키트의 가장 앞선 키트 이벤트 하나다.
 *
 * <ul>
 *   <li>수량은 이벤트의 stock 그대로다. 서버가 더하거나 빼지 않는다</li>
 *   <li>앞선다 = ts가 늦거나, ts가 같고 먼저 저장됐다(id가 작다). 비교만으로 정하므로 커밋 순서가 바뀌어도
 *       결과가 같고, 재시작 복원(DB에서 같은 규칙)과도 같다</li>
 *   <li>이벤트를 받기 전에는 init_stock, 시각은 초기 적재 시각. 이 시각은 이벤트 순서 비교에 쓰지 않는다</li>
 * </ul>
 * 메시지 처리 잠금 밖(커밋 뒤)에서 불리므로 바꾸는 일은 ConcurrentHashMap.compute 한 번으로 한다.
 */
class KitStockTracker {

    static final String KIT_CONSUMED = "KIT_CONSUMED";
    static final String KIT_SUPPLIED = "KIT_SUPPLIED";

    private final Map<Key, KitEvent> latest = new ConcurrentHashMap<>();
    /** 조합마다 처음 적재한 시각. 이벤트를 받기 전 updated_at */
    private final Map<Key, Instant> loadedAt = new ConcurrentHashMap<>();

    record Key(String zoneId, String kitCode) {
    }

    static boolean isKitEvent(String eventType) {
        return KIT_CONSUMED.equals(eventType) || KIT_SUPPLIED.equals(eventType);
    }

    /** 재고 기준 조합의 초기 적재 시각을 둔다. 이미 있는 조합은 바꾸지 않는다(기준정보 재적재 때 새 조합만) */
    void load(MasterData masterData, Instant at) {
        masterData.kitPolicies().forEach(p -> loadedAt.putIfAbsent(new Key(p.zoneId(), p.kitCode()), at));
    }

    /**
     * 이벤트가 지금 값보다 앞서면 바꾼다.
     *
     * @return 바꿨으면 true (이때만 화면에 보낸다)
     */
    boolean apply(String zoneId, KitEvent event) {
        boolean[] changed = {false};
        latest.compute(new Key(zoneId, event.kitCode()), (key, current) -> {
            if (current == null || event.supersedes(current)) {
                changed[0] = true;
                return event;
            }
            return current;
        });
        return changed[0];
    }

    /** 재시작 복원. 설비·키트별 최신 이벤트를 셀로 합친다. 재고 기준에 없는 조합(기준정보가 바뀐 경우)은 버린다 */
    void restore(List<KitEvent> events, MasterData masterData) {
        for (KitEvent event : events) {
            masterData.zoneOf(event.equipId())
                    .filter(zone -> masterData.kitPolicy(zone, event.kitCode()).isPresent())
                    .ifPresent(zone -> apply(zone, event));
        }
    }

    /** 재고 기준 순서(셀, 키트)로 지금 값 */
    List<KitStock> all(MasterData masterData) {
        return masterData.kitPolicies().stream()
                .sorted((a, b) -> a.zoneId().equals(b.zoneId())
                        ? a.kitCode().compareTo(b.kitCode()) : a.zoneId().compareTo(b.zoneId()))
                .map(this::toStock)
                .toList();
    }

    Optional<KitStock> find(MasterData masterData, String zoneId, String kitCode) {
        return masterData.kitPolicy(zoneId, kitCode).map(this::toStock);
    }

    /** 이벤트를 받은 조합만. 받기 전(init_stock만 있음)이면 empty (T3-93 정지 권고 결품 판단용) */
    Optional<KitStock> findReported(MasterData masterData, String zoneId, String kitCode) {
        return masterData.kitPolicy(zoneId, kitCode)
                .filter(p -> latest.containsKey(new Key(zoneId, kitCode)))
                .map(this::toStock);
    }

    private KitStock toStock(KitPolicy policy) {
        Key key = new Key(policy.zoneId(), policy.kitCode());
        KitEvent event = latest.get(key);
        if (event != null) {
            return new KitStock(policy.zoneId(), policy.kitCode(), event.stock(), policy.maxStock(),
                    policy.reorderPoint(), event.ts());
        }
        return new KitStock(policy.zoneId(), policy.kitCode(), policy.initStock(), policy.maxStock(),
                policy.reorderPoint(), loadedAt.get(key));
    }
}
