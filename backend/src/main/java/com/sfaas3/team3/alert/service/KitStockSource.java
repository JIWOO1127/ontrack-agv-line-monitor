package com.sfaas3.team3.alert.service;

import com.sfaas3.team3.tracking.domain.KitStock;
import java.util.Optional;

/**
 * 정지 권고가 결품을 판단할 때 읽는 셀 키트 재고 (T3-93). 실제 구현은 M8 TrackingService.reportedKitStock이고,
 * 시험에서는 가짜 구현으로 바꾼다 (AGENTS.md §5 외부 연결은 인터페이스 뒤에).
 *
 * 키트 이벤트(KIT_CONSUMED·KIT_SUPPLIED)를 받은 셀·키트만 값을 준다. 못 받았으면(init_stock만 있음) empty:
 * 받지 않은 값으로 결품을 판단하지 않는다.
 */
@FunctionalInterface
public interface KitStockSource {

    /** 키트 재고를 전혀 모름. 결품을 판단하지 않는다(키트 연결 전과 같다) */
    KitStockSource NONE = (zoneId, kitCode) -> Optional.empty();

    Optional<KitStock> find(String zoneId, String kitCode);
}
