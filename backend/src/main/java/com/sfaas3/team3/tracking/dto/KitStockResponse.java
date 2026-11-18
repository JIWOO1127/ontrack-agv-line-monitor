package com.sfaas3.team3.tracking.dto;

import com.sfaas3.team3.tracking.domain.KitStock;
import java.time.OffsetDateTime;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * 셀 키트 재고 하나 (T3-64, OpenAPI v0.1.1 KitStock). GET /api/kit-stocks 목록 항목과 /topic/kit-stocks 본문이 같다.
 *
 * @param qty        마지막 KIT_CONSUMED·KIT_SUPPLIED의 stock 그대로(음수 가능). 받기 전에는 init_stock
 * @param inboundQty 싣고 오는 중인 수량. FMS KIT_SUPPLY 계약(T3-45) 전이라 늘 0
 * @param updatedAt  마지막 키트 이벤트의 ts(+09:00). 받기 전에는 초기 적재 시각
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record KitStockResponse(
        String zoneId,
        String kitCode,
        int qty,
        int maxQty,
        int reorderPoint,
        int inboundQty,
        OffsetDateTime updatedAt) {

    /** T3-45(진행 중 KIT_SUPPLY 수량) 계약 전 값 */
    static final int UNKNOWN_INBOUND = 0;

    public static KitStockResponse from(KitStock s) {
        return new KitStockResponse(s.zoneId(), s.kitCode(), s.qty(), s.maxQty(), s.reorderPoint(), UNKNOWN_INBOUND,
                KstTime.of(s.updatedAt()));
    }
}
