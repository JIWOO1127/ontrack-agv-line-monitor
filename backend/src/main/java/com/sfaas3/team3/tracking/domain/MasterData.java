package com.sfaas3.team3.tracking.domain;

import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * M8이 검사와 판정에 쓰는 기준정보.
 * 지금은 시험용 값을 넣고(plan.md Scope), 3단계에서 설정 파일로 채운다.
 * 기준정보 JSON(docs/design/master-data/)을 실행 중에 읽는 기능은 M7 담당이라 여기서 만들지 않는다.
 *
 * @param kitCodes      키트 시트의 kit_code. 설비 이벤트 KIT_CONSUMED·KIT_SUPPLIED 검사에 쓴다 (T3-47)
 * @param steps         라우팅 공정. seq 순서로 정렬해 둔다 (같은 seq인 셀 S1~S4는 ID 순서)
 * @param commLostAfter 통신 끊김 판정 시간 (운영 기준 시트 "통신 끊김 판정 시간")
 * @param equipZones    설비 시트 equip_id → zone_id. 키트 이벤트를 셀에 매핑한다 (T3-64)
 * @param kitPolicies   재고 기준 시트 행(시트 순서). 받을 셀·키트 조합과 init·max·재주문점 (T3-64)
 * @param stationZones  스테이션 시트 station_id → zone_id. 공급 작업의 도착 셀을 찾는다 (T3-71)
 * @param nonMonitoredEquipIds 자체 status를 발행하지 않아 통신 끊김 감시에서 제외하는 충전기 ID들
 */
public record MasterData(
        Set<String> equipIds,
        Set<String> zoneIds,
        Set<String> agvIds,
        Set<String> specCodes,
        Set<String> kitCodes,
        List<StepDef> steps,
        Duration commLostAfter,
        Map<String, String> equipZones,
        List<KitPolicy> kitPolicies,
        Map<String, String> stationZones,
        Set<String> nonMonitoredEquipIds) {

    /** 통신 감시 구분이 없는 기존 호출은 모든 설비를 감시한다. */
    public MasterData(Set<String> equipIds, Set<String> zoneIds, Set<String> agvIds, Set<String> specCodes,
                      Set<String> kitCodes, List<StepDef> steps, Duration commLostAfter,
                      Map<String, String> equipZones, List<KitPolicy> kitPolicies, Map<String, String> stationZones) {
        this(equipIds, zoneIds, agvIds, specCodes, kitCodes, steps, commLostAfter,
                equipZones, kitPolicies, stationZones, Set.of());
    }

    /** 키트 재고를 쓰지 않는 기준정보 (설비 → 구역·재고 기준 없음). 키트 이벤트는 모두 거부된다 */
    public MasterData(Set<String> equipIds, Set<String> zoneIds, Set<String> agvIds, Set<String> specCodes,
                      Set<String> kitCodes, List<StepDef> steps, Duration commLostAfter) {
        this(equipIds, zoneIds, agvIds, specCodes, kitCodes, steps, commLostAfter,
                Map.of(), List.of(), Map.of());
    }

    /** T3-71 이전 호출부 호환. 스테이션 매핑이 필요 없는 기준정보는 빈 값으로 둔다. */
    public MasterData(Set<String> equipIds, Set<String> zoneIds, Set<String> agvIds, Set<String> specCodes,
                      Set<String> kitCodes, List<StepDef> steps, Duration commLostAfter,
                      Map<String, String> equipZones, List<KitPolicy> kitPolicies) {
        this(equipIds, zoneIds, agvIds, specCodes, kitCodes, steps, commLostAfter,
                equipZones, kitPolicies, Map.of());
    }

    public MasterData {
        // 밖에서 넘긴 컬렉션을 나중에 바꿔도 영향이 없도록 읽기 전용 복사본을 둔다.
        equipIds = Set.copyOf(equipIds);
        zoneIds = Set.copyOf(zoneIds);
        agvIds = Set.copyOf(agvIds);
        specCodes = Set.copyOf(specCodes);
        kitCodes = Set.copyOf(kitCodes);
        // Map.copyOf·Set.copyOf는 순서를 지키지 않는다. 공정은 순서가 뜻이 있으므로 정렬한 List로 둔다 (decision D-031)
        steps = steps.stream()
                .sorted(Comparator.comparingInt(StepDef::seq).thenComparing(StepDef::stepId))
                .toList();
        equipZones = Map.copyOf(equipZones);
        kitPolicies = List.copyOf(kitPolicies);
        stationZones = Map.copyOf(stationZones);
        nonMonitoredEquipIds = Set.copyOf(nonMonitoredEquipIds);
    }

    /** 기준정보 미등록(빈 기준정보로 시작, T3-24·T3-VVV): 설비·구역·AGV·공정이 하나도 없다 */
    public boolean isEmpty() {
        return equipIds.isEmpty() && zoneIds.isEmpty() && agvIds.isEmpty() && steps.isEmpty();
    }

    public boolean monitorsEquipment(String equipId) {
        return !nonMonitoredEquipIds.contains(equipId);
    }

    /** 설비가 놓인 구역 (설비 시트 zone_id) */
    public Optional<String> zoneOf(String equipId) {
        return Optional.ofNullable(equipZones.get(equipId));
    }

    /** 스테이션이 놓인 구역 (스테이션 시트 zone_id) */
    public Optional<String> stationZoneOf(String stationId) {
        return stationId == null ? Optional.empty() : Optional.ofNullable(stationZones.get(stationId));
    }

    /** 재고 기준 시트의 그 셀·키트 행. 없으면 그 조합의 키트 이벤트는 받지 않는다 */
    public Optional<KitPolicy> kitPolicy(String zoneId, String kitCode) {
        return kitPolicies.stream()
                .filter(p -> p.zoneId().equals(zoneId) && p.kitCode().equals(kitCode))
                .findFirst();
    }

    public Optional<StepDef> step(String stepId) {
        return steps.stream().filter(s -> s.stepId().equals(stepId)).findFirst();
    }

    public boolean hasStep(String stepId) {
        return step(stepId).isPresent();
    }
}
