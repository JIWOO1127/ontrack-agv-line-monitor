package com.sfaas3.team3.tracking.domain;

import java.time.Instant;

/**
 * 셀·키트 하나의 현재 재고 (T3-64). 키 = (zoneId, kitCode).
 *
 * @param qty       마지막 키트 이벤트의 stock. 이벤트를 받기 전에는 재고 기준의 init_stock
 * @param updatedAt 마지막 키트 이벤트의 ts. 이벤트를 받기 전에는 초기 적재 시각(순서 비교에는 쓰지 않는다)
 */
public record KitStock(String zoneId, String kitCode, int qty, int maxQty, int reorderPoint, int inboundQty,
                       Instant updatedAt) {
    public KitStock(String zoneId, String kitCode, int qty, int maxQty, int reorderPoint, Instant updatedAt) {
        this(zoneId, kitCode, qty, maxQty, reorderPoint, 0, updatedAt);
    }
}
