package com.sfaas3.team3.alert.service;

import com.sfaas3.team3.alert.domain.Alert;
import com.sfaas3.team3.alert.domain.AlertMasterData;
import com.sfaas3.team3.alert.domain.AlertNote;
import com.sfaas3.team3.alert.domain.AlertSettings;
import com.sfaas3.team3.tracking.domain.AgvStatus;
import com.sfaas3.team3.tracking.domain.FmsTask;
import com.sfaas3.team3.tracking.service.CurrentStateStore;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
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
 * 진행 없음(열린 AGV_STALLED) AGV도 쉬는 것으로 세지 않는다. 모양은 쉬는 AGV와 같아서 11/18에 여유를 크게 잡았다 (T3-75).
 * 복귀 중(T3-98): orderId가 PARK-(FMS가 일 없는 AGV를 대기 자리로 보내는 order, T3-92)이고 그 AGV에 끝나지 않은
 * fms/task가 없고 짐이 없으면 쉬는 AGV 후보로 센다(FMS가 취소해서 바로 쓸 수 있다). 위치는 멈춰 있으면 lastNodeId,
 * 달리는 중이면 다음 노드 + 지금 간선(길게 잡는 쪽). 달리는 중인데 다음 노드를 모르면 위치 모름.
 * M8 상태는 CurrentStateStore(인터페이스)로만 읽는다.
 */
public class AgvPositionEtaSource implements EtaSource {

    /** FMS가 task 없이 대기 자리로 보내는 order의 ID 접두어(T3-92, docs/design/agv-order-execution.md) */
    static final String PARK_ORDER_PREFIX = "PARK-";

    private static final DateTimeFormatter HMS =
            DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT).withZone(ZoneId.of("Asia/Seoul"));

    private final CurrentStateStore store;
    private final AlertMasterData master;
    private final AlertSettings settings;
    private final AlertBook book; // 열린 AGV_STALLED를 본다. AlertService가 정지 권고보다 먼저 판정해 넣는다

    public AgvPositionEtaSource(CurrentStateStore store, AlertMasterData master, AlertSettings settings,
                                AlertBook book) {
        this.store = store;
        this.master = master;
        this.settings = settings;
        this.book = book;
    }

    @Override
    public AgvEta etaToBf(Instant now) {
        double best = Double.POSITIVE_INFINITY;
        String bestAgv = null;
        boolean bestReturning = false;
        int noData = 0, lost = 0, busy = 0, unknownWork = 0, lowBattery = 0, unknownPlace = 0;
        // 진행 없음·통신 끊김으로 뺀 AGV 중 BF에 가장 가까운 시간. 계산에 쓴 AGV보다 가까우면 그것이 원인 (T3-100)
        double nearestStalled = Double.POSITIVE_INFINITY, nearestLost = Double.POSITIVE_INFINITY;
        List<String> stalled = new ArrayList<>();
        List<AlertNote> stalledActions = new ArrayList<>();
        for (String agvId : master.bodyAgvIds().stream().sorted().toList()) {
            Optional<AgvStatus> found = store.getAgv(agvId);
            if (found.isEmpty()) {
                noData++;
                continue;
            }
            AgvStatus agv = found.get();
            Optional<Alert> stall = book.active(AgvStallJudge.key(agvId));
            if (agv.commLost()) {
                lost++;
                nearestLost = Math.min(nearestLost, lastKnownTime(agv));
            } else if (stall.isPresent()) {
                nearestStalled = Math.min(nearestStalled, lastKnownTime(agv));
                // 진행 없음: 쉬는 AGV로 세지 않는다. 시작 시각은 AGV_STALLED의 since_at (없으면 연 시각 − 판정 시간)
                Instant since = stall.get().sinceAt() != null ? stall.get().sinceAt()
                        : stall.get().openedAt().minus(settings.agvStallAfter());
                stalled.add(agvId + "(" + (agv.lastNodeId() == null ? "위치 모름" : agv.lastNodeId()) + ", "
                        + HMS.format(since) + "부터)");
                stalledActions.addAll(stall.get().actions());
            } else if (returning(agv)) {
                // 복귀 중: 쉬는 AGV 후보. 배터리 기준 미만이면 충전 필요(지금과 같은 기준)
                if (agv.batteryCharge() < settings.chargeEntryPct()) {
                    lowBattery++;
                    continue;
                }
                Optional<Double> time = agv.driving()
                        ? master.timeToBfVia(agv.lastNodeId(), agv.nextNodeId()) // 다음 노드를 모르면 empty
                        : master.timeToBfAt(agv.lastNodeId());                    // 멈춰 있으면 서 있는 노드
                if (time.isEmpty()) {
                    unknownPlace++;
                } else if (time.get() < best) {
                    best = time.get();
                    bestAgv = agvId;
                    bestReturning = true;
                }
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
                    bestReturning = false;
                }
            }
        }
        // 모름: 이 AGV들은 후보로 쓰지 않지만 실제로는 올 수도 있다. 작업 중·진행 없음·충전 필요는 확정 (T3-87 4번)
        // 쉬는 AGV가 있으면 시간이 숫자라 판정에 영향이 없다: 무한대일 때만 모름을 표시한다
        boolean unknown = bestAgv == null && unknownWork + lost + unknownPlace + noData > 0;
        return new AgvEta(best, bestAgv,
                summary(bestAgv, best, bestReturning, busy, stalled, unknownWork, lowBattery, lost, unknownPlace,
                        noData),
                stalledActions, bestAgv == null ? Kind.NONE : Kind.IDLE, unknown,
                nearestStalled < best, nearestLost < best); // best가 ∞면 위치를 아는 뺀 AGV는 모두 더 가깝다
    }

    /** 뺀 AGV가 마지막으로 서 있던 노드에서 BF까지 시간. 스테이션이 아니라 모르면 ∞(더 가깝다고 보지 않는다) */
    private double lastKnownTime(AgvStatus agv) {
        return master.timeToBfFrom(agv.lastNodeId()).orElse(Double.POSITIVE_INFINITY);
    }

    /** PARK- order이고, 그 AGV에 끝나지 않은 fms/task가 없고, 짐이 없다 */
    private boolean returning(AgvStatus agv) {
        if (agv.orderId() == null || !agv.orderId().startsWith(PARK_ORDER_PREFIX) || !agv.loads().isEmpty()) {
            return false;
        }
        return store.allTasks().stream()
                .noneMatch(t -> agv.agvId().equals(t.agvId()) && !FmsTask.FINISHED.contains(t.status()));
    }

    private static String summary(String bestAgv, double best, boolean bestReturning, int busy, List<String> stalled,
                                  int unknownWork, int lowBattery, int lost, int unknownPlace, int noData) {
        List<String> parts = new ArrayList<>();
        if (busy > 0) parts.add("작업 중 " + busy + "대");
        if (!stalled.isEmpty()) parts.add("진행 없음 " + stalled.size() + "대");
        if (unknownWork > 0) parts.add("작업 여부 모름 " + unknownWork + "대");
        if (lowBattery > 0) parts.add("충전 필요 " + lowBattery + "대");
        if (lost > 0) parts.add("통신 끊김 " + lost + "대");
        if (unknownPlace > 0) parts.add("위치 모름 " + unknownPlace + "대");
        if (noData > 0) parts.add("받은 적 없음 " + noData + "대");
        String others = parts.isEmpty() ? "" : " (" + String.join(", ", parts) + ")";
        String stalledNote = stalled.isEmpty() ? "" : " · 진행 없음: " + String.join(", ", stalled);
        if (bestAgv == null) {
            return "쉬는 차체 AGV 없음" + others + stalledNote;
        }
        return "가장 가까운 쉬는 차체 AGV: " + bestAgv + " " + Math.round(best) + "초" + (bestReturning ? " (복귀 중)" : "")
                + others + stalledNote;
    }
}
