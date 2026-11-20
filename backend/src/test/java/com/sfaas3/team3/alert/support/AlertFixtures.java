package com.sfaas3.team3.alert.support;

import com.sfaas3.team3.alert.domain.AlertMasterData;
import com.sfaas3.team3.alert.domain.AlertSettings;
import com.sfaas3.team3.tracking.domain.AgvStatus;
import com.sfaas3.team3.tracking.domain.EquipState;
import com.sfaas3.team3.tracking.domain.EquipmentState;
import com.sfaas3.team3.tracking.domain.LineCondition;
import com.sfaas3.team3.tracking.domain.LineState;
import com.sfaas3.team3.tracking.domain.StepRecord;
import com.sfaas3.team3.tracking.domain.Vehicle;
import com.sfaas3.team3.tracking.repository.InMemoryCurrentStateStore;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * M9 시험용 기준값·기준정보와 M8 상태를 만드는 도구.
 * 값은 docs/design/master-data(settings 1·5·14·27~30행, zones, specs, equipment, nodes, stations, route_matrix)와 같게 둔다.
 */
public final class AlertFixtures {

    public static final Instant T0 = Instant.parse("2026-11-16T09:00:00Z");

    private AlertFixtures() {
    }

    /**
     * 택트 124, BF 2칸, 주의 124, 정지 권고 0, 해제 154, 판정 1초, 해제 유지 10초, 충전 진입 20%, 검사 라인 기준 "결정 필요",
     * 통신 끊김 판정 5초, AGV 진행 없음 판정 20초
     */
    public static AlertSettings settings() {
        return new AlertSettings(124, 2, 124, 0, 154, Duration.ofSeconds(1), Duration.ofSeconds(10), 20, null, null,
                Duration.ofSeconds(5), Duration.ofSeconds(20));
    }

    public static AlertMasterData master() {
        return master(Set.of());
    }

    public static AlertMasterData master(Set<String> nonMonitoredEquipIds) {
        return master(nonMonitoredEquipIds, Set.of("S1-EQ1", "S1-EQ2", "S1-PLC1", "S2-EQ1", "S2-EQ2",
                "S3-EQ1", "S3-EQ2", "S4-EQ1", "S4-EQ2", "Q-CV1", "CHA-EQ1", "CHB-EQ1"));
    }

    public static AlertMasterData master(Set<String> nonMonitoredEquipIds, Set<String> equipIds) {
        return new AlertMasterData(
                List.of("M1", "M2", "M3", "M4", "M5"),
                "BF",
                "ST-BF-OUT",
                Map.of("CARGO", List.of("S2", "S4"), "PASSENGER", List.of("S1", "S4"),
                        "WAV", List.of("S3", "S4"), "CHASSIS", List.of()),
                Map.of("S1", 240.0, "S2", 220.0, "S3", 600.0), // S4는 "사양별 셀과 같음"
                Map.of("S1", Set.of("S1-EQ1", "S1-EQ2", "S1-PLC1"), "S2", Set.of("S2-EQ1", "S2-EQ2"),
                        "S3", Set.of("S3-EQ1", "S3-EQ2"), "S4", Set.of("S4-EQ1", "S4-EQ2")),
                Map.of("D_WB", "ST-WAIT-B", "D_BF", "ST-BF-OUT", "D_S1", "ST-S1-N", "D_S2", "ST-S2-N",
                        "D_CHB1", "ST-CHB-1", "D_Q1", "ST-Q1-IN"),
                Map.of("ST-WAIT-B", 18.0, "ST-S1-N", 94.0, "ST-S2-N", 78.0, "ST-CHB-1", 16.0, "ST-Q1-IN", 28.0),
                Set.of("AGV-B01", "AGV-B02", "AGV-B03", "AGV-B04"),
                Set.of("Q-CV1"),
                equipIds,
                nonMonitoredEquipIds,
                Map.of("CARGO", "KIT-S2", "PASSENGER", "KIT-S1", "WAV", "KIT-S3"), // 키트 시트 (T3-93)
                Map.of("ST-S1-S", "S1", "ST-S2-S", "S2", "ST-S3-S", "S3", "ST-S4-S", "S4")); // 키트 하역 스테이션
    }

    // ---- M8 상태 만들기 (CurrentStateStore에 직접 넣는다) ----

    public static void bf(InMemoryCurrentStateStore store, LineCondition state, int occupied) {
        store.putLine(new LineState("BF", state, occupied, 2, null, T0, T0));
    }

    public static void line(InMemoryCurrentStateStore store, String zone, LineCondition state) {
        store.putLine(new LineState(zone, state, 0, 0, null, T0, T0));
    }

    /** 쉬는 AGV(남은 노드·엣지 없음, 서 있음, 싣지 않음, 배터리 80%) */
    public static void idleAgv(InMemoryCurrentStateStore store, String agvId, String node) {
        agv(store, agvId, node, "", List.of(), 80, false);
    }

    /** 작업 중인 AGV: 주문의 노드·엣지가 남아 있다 (VDA 5050 nodeStates·edgeStates, decision D-064) */
    public static void busyAgv(InMemoryCurrentStateStore store, String agvId, String node) {
        agvState(store, agvId, node, "T-000101", false, List.of(), 2, 1);
    }

    /** 남은 노드·엣지 없음, 서 있음 */
    public static void agv(InMemoryCurrentStateStore store, String agvId, String node, String orderId,
                           List<com.sfaas3.team3.tracking.dto.AgvStateMessage.Load> loads, double battery,
                           boolean commLost) {
        store.putAgv(new AgvStatus(agvId, 0.0, 0.0, 0.0, node, false, battery, orderId, loads, List.of(), 0, 0,
                commLost, 1, T0, T0));
    }

    /**
     * 작업 판단에 쓰는 값을 모두 정한다. 배터리 80%, 통신 정상.
     * @param remainingNodes 남은 노드 수(nodeStates 개수). null이면 모름(재시작 직후 등)
     */
    public static void agvState(InMemoryCurrentStateStore store, String agvId, String node, String orderId,
                                boolean driving, List<com.sfaas3.team3.tracking.dto.AgvStateMessage.Load> loads,
                                Integer remainingNodes, Integer remainingEdges) {
        store.putAgv(new AgvStatus(agvId, 0.0, 0.0, 0.0, node, driving, 80, orderId, loads, List.of(),
                remainingNodes, remainingEdges, false, 1, T0, T0));
    }

    /** 이 구역에서 secondsAgo초 전에 시작한 차 (아직 END 없음) */
    public static void carWorking(InMemoryCurrentStateStore store, String bodyNo, String spec, String zone,
                                  Instant now, long secondsAgo) {
        Instant start = now.minusSeconds(secondsAgo);
        store.putVehicle(new Vehicle(bodyNo, spec, null, null, T0,
                List.of(new StepRecord(zone, 1, start, start, null, null, null, false)), null, false));
    }

    /** BF에 secondsAgo초 전에 도착한 차 */
    public static void carInBf(InMemoryCurrentStateStore store, String bodyNo, String spec, Instant now,
                               long secondsAgo) {
        Instant arrived = now.minusSeconds(secondsAgo);
        store.putVehicle(new Vehicle(bodyNo, spec, null, null, T0,
                List.of(new StepRecord("BF", 1, arrived, null, null, null, null, false)), null, false));
    }

    /** 이 구역(셀)에 secondsAgo초 전에 도착했지만 아직 시작(START)하지 않은 차 (T3-93 결품 대기) */
    public static void carArrived(InMemoryCurrentStateStore store, String bodyNo, String spec, String zone,
                                  Instant now, long secondsAgo) {
        Instant arrived = now.minusSeconds(secondsAgo);
        store.putVehicle(new Vehicle(bodyNo, spec, null, null, T0,
                List.of(new StepRecord(zone, 1, arrived, null, null, null, null, false)), null, false));
    }

    public static void equipment(InMemoryCurrentStateStore store, String equipId, EquipState state) {
        store.putEquipment(EquipmentState.first(equipId, state, null, state == EquipState.FAULT ? "E-1" : null,
                T0, T0));
    }
}
