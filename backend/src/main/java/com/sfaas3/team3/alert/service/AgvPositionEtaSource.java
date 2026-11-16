package com.sfaas3.team3.alert.service;

import com.sfaas3.team3.alert.domain.AlertMasterData;
import com.sfaas3.team3.alert.domain.AlertSettings;
import com.sfaas3.team3.tracking.domain.AgvStatus;
import com.sfaas3.team3.tracking.service.CurrentStateStore;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * ETA_agv→BF 오늘 버전 (decision D-056): FMS task가 아직 없으므로
 * 쉬는 차체 AGV 중 BF 출구까지 빈 차 이동 시간(구간 거리표 time_empty_s)이 가장 짧은 것.
 *
 * 쉬는 AGV = 통신 정상 + 작업 없음 + 배터리 ≥ 충전 진입 기준 + 위치를 앎.
 * 작업 중 = nodeStates·edgeStates가 남아 있음, 또는 주행 중, 또는 짐을 싣고 있음 (decision D-064).
 * orderId는 보지 않는다: VDA 5050은 주문을 끝내거나 취소해도 orderId를 남긴다.
 * 남은 노드·엣지 수를 모르면(메시지에 없음, 재시작 직후) 쉬는 것으로 세지 않는다(위험 쪽으로 본다).
 * 위치는 VDA 5050 lastNodeId → 노드 시트의 스테이션 → 거리표. 노드가 스테이션이 아니면(통로 중간) 위치 모름으로 본다.
 * M8 상태는 CurrentStateStore(인터페이스)로만 읽는다.
 */
public class AgvPositionEtaSource implements EtaSource {

    private final CurrentStateStore store;
    private final AlertMasterData master;
    private final AlertSettings settings;

    public AgvPositionEtaSource(CurrentStateStore store, AlertMasterData master, AlertSettings settings) {
        this.store = store;
        this.master = master;
        this.settings = settings;
    }

    @Override
    public AgvEta etaToBf(Instant now) {
        double best = Double.POSITIVE_INFINITY;
        String bestAgv = null;
        int noData = 0, lost = 0, busy = 0, unknownWork = 0, lowBattery = 0, unknownPlace = 0;
        for (String agvId : master.bodyAgvIds().stream().sorted().toList()) {
            Optional<AgvStatus> found = store.getAgv(agvId);
            if (found.isEmpty()) {
                noData++;
                continue;
            }
            AgvStatus agv = found.get();
            if (agv.commLost()) {
                lost++;
            } else if (agv.driving() || !agv.loads().isEmpty()) {
                busy++; // 남은 노드 수를 몰라도 확실히 작업 중
            } else if (agv.remainingNodes() == null || agv.remainingEdges() == null) {
                unknownWork++;
            } else if (agv.remainingNodes() > 0 || agv.remainingEdges() > 0) {
                busy++; // 주문의 노드·엣지가 남아 있다
            } else if (agv.batteryCharge() < settings.chargeEntryPct()) {
                lowBattery++; // 충전하러 가야 하는 AGV
            } else {
                Optional<Double> time = master.timeToBfFrom(agv.lastNodeId());
                if (time.isEmpty()) {
                    unknownPlace++;
                } else if (time.get() < best) {
                    best = time.get();
                    bestAgv = agvId;
                }
            }
        }
        return new AgvEta(best, bestAgv,
                summary(bestAgv, best, busy, unknownWork, lowBattery, lost, unknownPlace, noData));
    }

    private static String summary(String bestAgv, double best, int busy, int unknownWork, int lowBattery, int lost,
                                  int unknownPlace, int noData) {
        List<String> parts = new ArrayList<>();
        if (busy > 0) parts.add("작업 중 " + busy + "대");
        if (unknownWork > 0) parts.add("작업 여부 모름 " + unknownWork + "대");
        if (lowBattery > 0) parts.add("충전 필요 " + lowBattery + "대");
        if (lost > 0) parts.add("통신 끊김 " + lost + "대");
        if (unknownPlace > 0) parts.add("위치 모름 " + unknownPlace + "대");
        if (noData > 0) parts.add("받은 적 없음 " + noData + "대");
        String others = parts.isEmpty() ? "" : " (" + String.join(", ", parts) + ")";
        if (bestAgv == null) {
            return "쉬는 차체 AGV 없음" + others;
        }
        return "가장 가까운 쉬는 차체 AGV: " + bestAgv + " " + Math.round(best) + "초" + others;
    }
}
