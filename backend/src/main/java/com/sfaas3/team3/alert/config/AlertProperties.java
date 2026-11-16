package com.sfaas3.team3.alert.config;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * application.yml의 ontrack.alert. 기준정보 시트에 없는 값만 둔다 (decision D-057, D-059).
 *
 * @param enabled              false면 M9를 만들지 않는다(DB 없는 테스트용 기본값)
 * @param clearHoldSeconds     해제 기준 이상인 상태가 이 시간 이어지면 해제 (계약 §4 "10초")
 * @param inverterEquipmentIds FAULT를 INV_TRIP으로 볼 인버터 설비 (가정, 인버터 trip 수집 T3-13이 들어오면 바꾼다)
 */
@ConfigurationProperties(prefix = "ontrack.alert")
public record AlertProperties(boolean enabled, long clearHoldSeconds, List<String> inverterEquipmentIds) {

    public AlertProperties {
        inverterEquipmentIds = inverterEquipmentIds == null ? List.of() : List.copyOf(inverterEquipmentIds);
    }
}
