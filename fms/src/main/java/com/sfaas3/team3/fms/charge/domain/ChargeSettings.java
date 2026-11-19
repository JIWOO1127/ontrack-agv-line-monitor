package com.sfaas3.team3.fms.charge.domain;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 충전 설정 값 객체. 값은 모두 바깥(기준정보 운영 기준·스테이션)에서 받는다. 이 클래스에는 기본값이 없다.
 *
 * @param entryPct   배터리가 이 값 <b>이하</b>이면 충전이 필요하다(운영 기준 "충전 진입 기준")
 * @param releasePct 충전이 필요한 AGV 는 이 값 <b>이상</b>이 되어야 풀린다(운영 기준 "충전 완료 기준")
 * @param chargers   충전기 자리 목록(존별 2기 등)
 */
public record ChargeSettings(double entryPct, double releasePct, List<Charger> chargers) {

    /**
     * 충전기 자리 하나.
     *
     * @param stationId 기준정보 스테이션 ID(예: ST-CHB-1). 자리의 ID 이기도 하다
     * @param zoneId    충전 존(예: CH-B 차체, CH-A 부품)
     */
    public record Charger(String stationId, String zoneId) {
        public Charger {
            if (stationId == null || stationId.isBlank() || zoneId == null || zoneId.isBlank()) {
                throw new IllegalArgumentException("충전기에는 스테이션 ID 와 존이 필요하다: " + stationId + ", " + zoneId);
            }
        }
    }

    public ChargeSettings {
        if (!isPct(entryPct) || !isPct(releasePct)) {
            throw new IllegalArgumentException("충전 기준은 0~100 사이 숫자여야 한다: " + entryPct + ", " + releasePct);
        }
        if (releasePct <= entryPct) {
            throw new IllegalArgumentException("충전 완료 기준(" + releasePct + ")은 진입 기준(" + entryPct + ")보다 커야 한다");
        }
        if (chargers == null) {
            throw new IllegalArgumentException("충전기 목록이 없다");
        }
        Set<String> ids = new HashSet<>();
        for (Charger c : chargers) {
            if (!ids.add(c.stationId())) {
                throw new IllegalArgumentException("충전기 스테이션이 겹친다: " + c.stationId());
            }
        }
        chargers = List.copyOf(chargers);
    }

    private static boolean isPct(double v) {
        return !Double.isNaN(v) && !Double.isInfinite(v) && v >= 0 && v <= 100;
    }
}
