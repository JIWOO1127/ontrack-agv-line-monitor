package com.sfaas3.team3.alert.domain;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * M9가 계산에 쓰는 기준정보. 기준정보 시트(zones, specs, equipment, nodes, stations, route_matrix, agvs)에서 만든다.
 *
 * @param mainZones       메인 라인 컨베이어 구역, 흐름 순서(M1~M5). 마지막이 BF 바로 앞
 * @param bfZone          버퍼 구역 ID (BF)
 * @param bfStation       BF 출구 스테이션 (ST-BF-OUT). 차체 AGV가 차를 싣는 곳
 * @param specCells       사양 → 목적 셀 [기본, 넘침]. 셀이 없는 사양(CHASSIS)은 빈 목록
 * @param cellCycles      셀 → 사이클(초). 값이 "사양별 셀과 같음"인 셀(S4)은 없다: 그 차 사양의 기본 셀 사이클을 쓴다
 * @param cellEquipments  셀 → 그 셀의 설비 ID들. 하나라도 고장·통신 끊김이면 셀을 못 쓴다고 본다
 * @param nodeStations    노드 → 스테이션 (AGV lastNodeId로 위치를 찾는다)
 * @param timeToBfEmpty   스테이션 → BF 출구까지 빈 차 이동 시간(초, 구간 거리표 time_empty_s)
 * @param bodyAgvIds      차체 AGV ID들
 * @param inverterEquipIds 인버터 설비 ID들 (FAULT면 INV_TRIP)
 * @param equipIds        현재 기준정보에 있는 설비 ID들
 * @param nonMonitoredEquipIds 자체 status를 발행하지 않아 통신 끊김을 감시하지 않는 설비 ID들
 * @param specKits        사양 → 그 사양 차가 셀에서 쓰는 키트 코드 (키트 시트, T3-93). 키트가 없는 사양은 없다
 * @param kitStationZones 키트 하역 스테이션 → 셀 (스테이션 시트, KIT_SUPPLY task의 to_station을 셀로 바꾼다, T3-93)
 * @param nodeTimeToBf    차체 통로망 노드 → BF 출구까지 빈 차 시간(초, 올림). 거리표와 같은 속도(T3-98)
 * @param edgeTimeEmpty   차체 간선(양방향, {@link #edgeKey}) → 빈 차 시간(초, 올림)
 */
public record AlertMasterData(
        List<String> mainZones,
        String bfZone,
        String bfStation,
        Map<String, List<String>> specCells,
        Map<String, Double> cellCycles,
        Map<String, Set<String>> cellEquipments,
        Map<String, String> nodeStations,
        Map<String, Double> timeToBfEmpty,
        Set<String> bodyAgvIds,
        Set<String> inverterEquipIds,
        Set<String> equipIds,
        Set<String> nonMonitoredEquipIds,
        Map<String, String> specKits,
        Map<String, String> kitStationZones,
        Map<String, Double> nodeTimeToBf,
        Map<String, Double> edgeTimeEmpty) {

    public AlertMasterData {
        mainZones = List.copyOf(mainZones);
        specCells = Map.copyOf(specCells);
        cellCycles = Map.copyOf(cellCycles);
        cellEquipments = Map.copyOf(cellEquipments);
        nodeStations = Map.copyOf(nodeStations);
        timeToBfEmpty = Map.copyOf(timeToBfEmpty);
        bodyAgvIds = Set.copyOf(bodyAgvIds);
        inverterEquipIds = Set.copyOf(inverterEquipIds);
        equipIds = Set.copyOf(equipIds);
        nonMonitoredEquipIds = Set.copyOf(nonMonitoredEquipIds);
        specKits = Map.copyOf(specKits);
        kitStationZones = Map.copyOf(kitStationZones);
        nodeTimeToBf = Map.copyOf(nodeTimeToBf);
        edgeTimeEmpty = Map.copyOf(edgeTimeEmpty);
    }

    /** 키트 기준정보(T3-93) 추가 전 호출부와의 호환 생성자. 키트 없음 = 결품을 판단하지 않는다. 통로 시간도 없음 */
    public AlertMasterData(List<String> mainZones, String bfZone, String bfStation,
                           Map<String, List<String>> specCells, Map<String, Double> cellCycles,
                           Map<String, Set<String>> cellEquipments, Map<String, String> nodeStations,
                           Map<String, Double> timeToBfEmpty, Set<String> bodyAgvIds, Set<String> inverterEquipIds,
                           Set<String> equipIds, Set<String> nonMonitoredEquipIds) {
        this(mainZones, bfZone, bfStation, specCells, cellCycles, cellEquipments, nodeStations, timeToBfEmpty,
                bodyAgvIds, inverterEquipIds, equipIds, nonMonitoredEquipIds, Map.of(), Map.of());
    }

    /** 통로 노드 시간(T3-98) 추가 전 호출부와의 호환 생성자. 통로 위치는 위치 모름 */
    public AlertMasterData(List<String> mainZones, String bfZone, String bfStation,
                           Map<String, List<String>> specCells, Map<String, Double> cellCycles,
                           Map<String, Set<String>> cellEquipments, Map<String, String> nodeStations,
                           Map<String, Double> timeToBfEmpty, Set<String> bodyAgvIds, Set<String> inverterEquipIds,
                           Set<String> equipIds, Set<String> nonMonitoredEquipIds,
                           Map<String, String> specKits, Map<String, String> kitStationZones) {
        this(mainZones, bfZone, bfStation, specCells, cellCycles, cellEquipments, nodeStations, timeToBfEmpty,
                bodyAgvIds, inverterEquipIds, equipIds, nonMonitoredEquipIds, specKits, kitStationZones,
                Map.of(), Map.of());
    }

    /** 간선 키. 양방향이라 두 노드 ID를 사전순으로 붙인다 */
    public static String edgeKey(String a, String b) {
        return a.compareTo(b) <= 0 ? a + "|" + b : b + "|" + a;
    }

    /** 통로 노드 시간을 더한 복사본(시험·조립용) */
    public AlertMasterData withAisleTimes(Map<String, Double> nodeTimes, Map<String, Double> edgeTimes) {
        return new AlertMasterData(mainZones, bfZone, bfStation, specCells, cellCycles, cellEquipments, nodeStations,
                timeToBfEmpty, bodyAgvIds, inverterEquipIds, equipIds, nonMonitoredEquipIds, specKits, kitStationZones,
                nodeTimes, edgeTimes);
    }

    /**
     * 이 노드에 서 있는 AGV의 BF까지 시간(T3-98). 스테이션 노드는 거리표 값(지금과 같음), 통로 노드는 노드별 시간.
     * 둘 다 없으면 empty.
     */
    public Optional<Double> timeToBfAt(String nodeId) {
        Optional<Double> station = timeToBfFrom(nodeId);
        if (station.isPresent()) {
            return station;
        }
        return Optional.ofNullable(nodeId == null ? null : nodeTimeToBf.get(nodeId));
    }

    /**
     * 달리는 중인 AGV(lastNode → nextNode 간선 위)의 BF까지 시간 = 다음 노드 시간 + 그 간선 전체 시간(T3-98).
     * 간선 위 어디인지 몰라 간선 하나를 통째로 더한다: 길게 잡는 쪽(정지 권고는 늦는 것보다 빠른 게 안전).
     * 간선이 없거나 다음 노드 시간을 모르면 empty.
     */
    public Optional<Double> timeToBfVia(String lastNodeId, String nextNodeId) {
        if (lastNodeId == null || nextNodeId == null) {
            return Optional.empty();
        }
        Double edge = edgeTimeEmpty.get(edgeKey(lastNodeId, nextNodeId));
        if (edge == null) {
            return Optional.empty();
        }
        return timeToBfAt(nextNodeId).map(t -> t + edge);
    }

    /** 빈 기준정보(T3-24 빈 공장 시작). BF가 없어(null) 정지 권고 계산을 건너뛴다(LineStopMarginCalculator) */
    public static AlertMasterData empty(Set<String> inverterEquipIds) {
        return new AlertMasterData(List.of(), null, null, Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), Set.of(),
                inverterEquipIds, Set.of(), Set.of());
    }

    /** 기준정보 미등록(빈 기준정보, T3-VVV): BF·메인 라인·설비·AGV가 하나도 없다. 이때 1초 판정을 돌리지 않는다 */
    public boolean isEmpty() {
        return bfZone == null && mainZones.isEmpty() && equipIds.isEmpty() && bodyAgvIds.isEmpty();
    }

    /** 이 사양의 차가 이 셀에서 걸리는 사이클(초). S4처럼 셀 값이 없으면 기본 셀 값 */
    public double cycleOf(String cell, String spec) {
        Double own = cellCycles.get(cell);
        if (own != null) {
            return own;
        }
        List<String> cells = spec == null ? List.of() : specCells.getOrDefault(spec, List.of());
        return cells.isEmpty() ? 0 : cellCycles.getOrDefault(cells.getFirst(), 0.0);
    }

    /** 이 노드에 있는 AGV가 BF 출구까지 가는 시간. 노드가 스테이션이 아니거나 거리표에 없으면 empty */
    public Optional<Double> timeToBfFrom(String nodeId) {
        String station = nodeId == null ? null : nodeStations.get(nodeId);
        if (station == null) {
            return Optional.empty();
        }
        if (station.equals(bfStation)) {
            return Optional.of(0.0); // 이미 BF 출구에 있다
        }
        return Optional.ofNullable(timeToBfEmpty.get(station));
    }
}
