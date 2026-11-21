package com.sfaas3.team3.fms.masterdata.domain;

import com.sfaas3.team3.fms.charge.domain.ChargeSettings;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 기준정보(그래프, 스테이션→노드, AGV 목록, 사양→셀 규칙, 기준값). 순수 Java 모델.
 *
 * <p>JSON 로더는 아직 없다: `docs/design/master-data/*.json` 의 스키마(컬럼명)를 받지 못했기 때문이다.
 * 로더가 생기면 이 모델을 채우도록 한다(계획 단계 1).
 */
public record MasterData(Graph graph, Map<String, Station> stations, Map<String, AgvProfile> agvs,
                         Map<String, SpecRule> specs, Settings settings, List<KitPolicy> kitPolicies,
                         ChargeSettings chargeSettings, Map<String, String> chargeZoneOfAgv,
                         Map<String, String> homeNodeOfAgv) {

    /** 대기 자리를 모르는 곳(시험 등)에서 쓰는 생성자. 대기 자리 복귀는 할 수 없다(home 없음). */
    public MasterData(Graph graph, Map<String, Station> stations, Map<String, AgvProfile> agvs,
                      Map<String, SpecRule> specs, Settings settings, List<KitPolicy> kitPolicies,
                      ChargeSettings chargeSettings, Map<String, String> chargeZoneOfAgv) {
        this(graph, stations, agvs, specs, settings, kitPolicies, chargeSettings, chargeZoneOfAgv, Map.of());
    }

    /** 충전 기준을 모르는 곳(시험 등)에서 쓰는 생성자. 충전 관리는 꺼진다(chargeSettings null). */
    public MasterData(Graph graph, Map<String, Station> stations, Map<String, AgvProfile> agvs,
                      Map<String, SpecRule> specs, Settings settings, List<KitPolicy> kitPolicies) {
        this(graph, stations, agvs, specs, settings, kitPolicies, null, Map.of());
    }

    /** 재고 기준을 모르는 곳(시험 등)에서 쓰는 생성자. */
    public MasterData(Graph graph, Map<String, Station> stations, Map<String, AgvProfile> agvs,
                      Map<String, SpecRule> specs, Settings settings) {
        this(graph, stations, agvs, specs, settings, List.of());
    }

    public enum AgvType { BODY, PARTS }

    /**
     * 셀·키트별 재고 기준(`inventory_policy`). 같은 구역에 키트가 여러 종류면(S4) 키트마다 따로 센다.
     *
     * @param reorderPoint 이 수량 이하이면 공급이 필요하다
     * @param supplyQty    한 번에 공급하는 수량
     */
    public record KitPolicy(String zoneId, String kitCode, int initStock, int maxStock, int reorderPoint,
                            int supplyQty) {}

    public Optional<KitPolicy> kitPolicy(String zoneId, String kitCode) {
        return kitPolicies.stream()
                .filter(p -> p.zoneId().equals(zoneId) && p.kitCode().equals(kitCode)).findFirst();
    }

    /** @param network 이 AGV 가 다니는 통로망(차체/부품). */
    public record AgvProfile(String agvId, AgvType type, String network) {}

    public record Station(String stationId, String nodeId) {}

    /** 사양 코드 → 기본 셀, 차 있으면/고장이면 넘길 셀(S4). */
    public record SpecRule(String specCode, String defaultCell, String overflowCell) {}

    /**
     * @param commLost        이 시간 안에 AGV state 가 오지 않으면 통신 끊김(계획: 5초)
     * @param bufferStation   task 1 의 출발(BF)
     * @param inspectionStation task 2 의 도착(Q1)
     * @param emptySpeedMps   빈 차 주행 속도(운영 기준 "AGV 무적재 속도", 1.2 m/s)
     * @param loadedSpeedMps  적재 주행 속도(운영 기준 "AGV 적재 속도", 1.0 m/s)
     * @param reassignWait    끊김 판정 뒤 재배정까지 더 기다리는 시간(운영 기준 "재배정 대기 시간", 없으면 10초)
     * @param agvStallAfter   빈 채로 서 있으면 진행 없음으로 보는 시간(운영 기준 "AGV 진행 없음 판정 시간", 없으면 20초, T3-77)
     * @param parkReturnEnabled 일 없는 AGV 를 자기 대기 자리로 보내는가(운영 기준 "대기 자리 복귀" = 켜짐, 없으면 꺼짐, T3-92)
     * @param parkReturnAfter   일 없이 멈춘 상태가 이만큼 이어지면 복귀(운영 기준 "대기 자리 복귀 대기 시간", 없으면 10초)
     */
    public record Settings(Duration commLost, String bufferStation, String inspectionStation,
                           double emptySpeedMps, double loadedSpeedMps, Duration reassignWait,
                           Duration agvStallAfter, boolean parkReturnEnabled, Duration parkReturnAfter) {
        /** 운영 기준 "재배정 대기 시간"이 없을 때 쓰는 값(interface.md §3.9 4-1: 10초). */
        public static final Duration DEFAULT_REASSIGN_WAIT = Duration.ofSeconds(10);
        /** 운영 기준 "AGV 진행 없음 판정 시간"이 없을 때 쓰는 값(가정 20초, 백엔드 T3-75 와 같은 기본값). */
        public static final Duration DEFAULT_AGV_STALL_AFTER = Duration.ofSeconds(20);
        /** 운영 기준 "대기 자리 복귀 대기 시간"이 없을 때 쓰는 값(가정 10초, T3-92). */
        public static final Duration DEFAULT_PARK_RETURN_AFTER = Duration.ofSeconds(10);

        public Settings(Duration commLost, String bufferStation, String inspectionStation,
                        double emptySpeedMps, double loadedSpeedMps, Duration reassignWait,
                        Duration agvStallAfter) {
            this(commLost, bufferStation, inspectionStation, emptySpeedMps, loadedSpeedMps, reassignWait,
                    agvStallAfter, false, DEFAULT_PARK_RETURN_AFTER); // 복귀는 기본 꺼짐
        }

        public Settings(Duration commLost, String bufferStation, String inspectionStation,
                        double emptySpeedMps, double loadedSpeedMps, Duration reassignWait) {
            this(commLost, bufferStation, inspectionStation, emptySpeedMps, loadedSpeedMps, reassignWait,
                    DEFAULT_AGV_STALL_AFTER);
        }

        public Settings(Duration commLost, String bufferStation, String inspectionStation,
                        double emptySpeedMps, double loadedSpeedMps) {
            this(commLost, bufferStation, inspectionStation, emptySpeedMps, loadedSpeedMps, DEFAULT_REASSIGN_WAIT);
        }

        public Settings(Duration commLost, String bufferStation, String inspectionStation) {
            this(commLost, bufferStation, inspectionStation, 1.2, 1.0);
        }

        public static Settings defaults() {
            return new Settings(Duration.ofSeconds(5), "BF", "Q1");
        }
    }

    public Optional<String> nodeOfStation(String stationId) {
        Station s = stations.get(stationId);
        return s == null ? Optional.empty() : Optional.of(s.nodeId());
    }
}
