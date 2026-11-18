package com.sfaas3.team3.tracking.domain;

/**
 * 기준정보 재고 기준 시트 한 행 (inventory_policy.json, T3-64). 셀·키트 조합 하나의 재고 기준.
 * 이 시트에 있는 조합만 키트 이벤트를 받고 재고 목록에 나온다.
 *
 * @param initStock    이벤트를 받기 전 수량 (init_stock)
 * @param maxStock     최대 적재 수량 (max_stock → 응답 max_qty)
 * @param reorderPoint 재주문점 (reorder_point)
 */
public record KitPolicy(String zoneId, String kitCode, int initStock, int maxStock, int reorderPoint) {
}
