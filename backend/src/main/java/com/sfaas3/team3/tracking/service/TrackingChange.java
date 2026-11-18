package com.sfaas3.team3.tracking.service;

/**
 * M8 상태가 바뀌었다는 알림. 무엇이 바뀌었는지만 담고, 값은 받는 쪽이 TrackingService에서 읽는다.
 *
 * @param id 설비 ID, 구역 ID, AGV ID, 차체 번호, FMS task ID, 키트 재고는 "zone_id/kit_code"
 */
public record TrackingChange(Kind kind, String id) {

    /** 키트 재고 id의 구역·키트 구분자. 구역·키트 코드에는 쓰이지 않는다 */
    public static final String KIT_STOCK_SEPARATOR = "/";

    public enum Kind { EQUIPMENT, LINE, AGV, VEHICLE, TASK, KIT_STOCK }

    /** 셀 키트 재고 하나가 바뀜 (T3-64) */
    public static TrackingChange kitStock(String zoneId, String kitCode) {
        return new TrackingChange(Kind.KIT_STOCK, zoneId + KIT_STOCK_SEPARATOR + kitCode);
    }
}
