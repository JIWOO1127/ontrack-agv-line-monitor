package com.sfaas3.team3.alert.service;

import com.sfaas3.team3.alert.domain.Alert;
import com.sfaas3.team3.alert.domain.AlertMasterData;
import com.sfaas3.team3.alert.domain.AlertNote;
import com.sfaas3.team3.tracking.domain.AgvStatus;
import com.sfaas3.team3.tracking.domain.FmsTask;
import com.sfaas3.team3.tracking.service.CurrentStateStore;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * ETA_agv→BF: BF 픽업을 맡은 AGV가 있으면 그 AGV의 슬롯 해제 ETA(fms/task pickup_eta_s)를 쓴다 (T3-87).
 * 담당 AGV는 작업 중이라 쉬는 AGV 계산에서 빠지므로, 이것이 없으면 오고 있는 AGV가 있어도 ∞가 된다.
 *
 * <p>계약(11/20 예림님 합의): pickup_eta_s = BF 픽업 task가 TO_DROPOFF(슬롯 해제)로 바뀌기까지 남은 초.
 * 받은 값을 그대로 쓰고 ts 이후 시간을 빼지 않는다(정지한 AGV를 구분할 수 없어 빼면 멈춘 AGV가 0초가 된다).
 * 그대로 쓴다고 안전하지는 않다: AGV가 멈추거나 늦으면 받은 값이 실제보다 작다(낙관적). 아래 무효 판정은 오래 멈춘 값을
 * 걸러 낼 뿐 감지 전(최대 staleAfter, 진행 없음 판정 시간)의 오차는 막지 못한다 (interface.md §3.7).
 * 0이어도 픽업 완료가 아니다. 해제는 status가 TO_DROPOFF로 바뀌는 것으로만 안다(그때부터 대상이 아님).
 *
 * <p>무효 = 값 없음(null), ts가 staleAfter보다 오래됨, 담당 AGV 통신 끊김·상태 모름, 열린 AGV_STALLED.
 * 유효한 담당 AGV가 하나도 없으면 쉬는 AGV 계산(fallback)으로 대체하고 "확인 필요"를 적는다 (결정 (b), 11/20).
 * OnTrack은 AGV paused를 받지 않는다. paused는 FMS가 보내는 null로만 안다.
 */
public class BfPickupEtaSource implements EtaSource {

    /** 오래된 값 기준. 11/20 합의한 임시값 (FMS는 주기 재발행 없이 ETA 5초 이상 변화 때만 보낸다) */
    public static final Duration DEFAULT_STALE_AFTER = Duration.ofSeconds(30);

    private static final String BODY_TRANSFER = "BODY_TRANSFER";
    /** 아직 BF 슬롯을 차지하고 있는 픽업 단계. TO_DROPOFF부터는 슬롯이 비었다 */
    private static final Set<String> BEFORE_PICKUP = Set.of("ASSIGNED", "TO_PICKUP", "LOADING");
    /** 무효 이유: 담당 AGV 통신 끊김. 원인 줄 문구이자 결정 원인 AGV_COMM_LOST 판단에 쓴다 */
    private static final String COMM_LOST = "통신 끊김";

    private final CurrentStateStore store;
    private final AlertMasterData master;
    private final AlertBook book;
    private final EtaSource fallback;
    private final Duration staleAfter;

    public BfPickupEtaSource(CurrentStateStore store, AlertMasterData master, AlertBook book, EtaSource fallback,
                             Duration staleAfter) {
        this.store = store;
        this.master = master;
        this.book = book;
        this.fallback = fallback;
        this.staleAfter = staleAfter;
    }

    @Override
    public AgvEta etaToBf(Instant now) {
        List<FmsTask> pickups = store.allTasks().stream()
                .filter(t -> BODY_TRANSFER.equals(t.type()))
                .filter(t -> t.fromStation() != null && t.fromStation().equals(master.bfStation()))
                .filter(t -> BEFORE_PICKUP.contains(t.status()))
                .filter(t -> t.agvId() != null)
                .sorted(Comparator.comparing(FmsTask::agvId).thenComparing(FmsTask::taskId))
                .toList();
        if (pickups.isEmpty()) {
            return fallback.etaToBf(now);
        }

        FmsTask best = null;
        List<String> unknown = new ArrayList<>();
        List<Alert> stalls = new ArrayList<>();
        boolean commLost = false; // 담당 AGV가 통신 끊김으로 무효 → 결정 원인 AGV_COMM_LOST (T3-100)
        for (FmsTask t : pickups) {
            Optional<Alert> stall = book.active(AgvStallJudge.key(t.agvId()));
            String reason = invalidReason(t, now, stall.isPresent());
            if (reason != null) {
                unknown.add(t.agvId() + " ETA 확인 필요(" + reason + ")");
                stall.ifPresent(stalls::add);
                commLost |= COMM_LOST.equals(reason);
            } else if (best == null || t.pickupEtaS() < best.pickupEtaS()) {
                best = t;
            }
        }

        if (best != null) {
            String summary = "BF 픽업 담당 " + best.agvId() + " " + best.pickupEtaS() + "초"
                    + (unknown.isEmpty() ? "" : " · " + String.join(", ", unknown));
            // 다른 담당 AGV가 진행 없음·통신 끊김으로 무효면 그 AGV 대신 이 AGV를 쓰는 것이다(대체, T3-100)
            return new AgvEta(best.pickupEtaS(), best.agvId(), summary, List.of(), Kind.PICKUP, false,
                    !stalls.isEmpty(), commLost);
        }

        // 담당 AGV가 모두 무효: 오고 있다고 볼 근거가 없다. 쉬는 AGV 계산으로 대체 (결정 (b))
        AgvEta idle = fallback.etaToBf(now);
        List<AlertNote> actions = new ArrayList<>(idle.stalledActions());
        for (Alert s : stalls) {
            s.actions().stream().filter(a -> !actions.contains(a)).forEach(actions::add);
        }
        // 담당 AGV의 ETA를 모르면(값 없음·오래됨·통신 끊김·상태 모름) 그 AGV가 오고 있을 수도 있다: 모름.
        // 진행 없음만이 이유면 확정이다 (T3-87 4번)
        boolean pickupUnknown = unknown.size() > stalls.size();
        return new AgvEta(idle.seconds(), idle.agvId(),
                "BF 픽업 담당 " + String.join(", ", unknown) + " · " + idle.summary(), actions, idle.kind(),
                pickupUnknown || idle.unknown(), !stalls.isEmpty() || idle.stalled(), commLost || idle.commLost());
    }

    /** @return 무효 이유. 유효하면 null */
    private String invalidReason(FmsTask t, Instant now, boolean stalled) {
        if (t.pickupEtaS() == null) {
            return "값 없음";
        }
        Duration age = Duration.between(t.ts(), now);
        if (age.compareTo(staleAfter) > 0) {
            return age.toSeconds() + "초 전 값";
        }
        Optional<AgvStatus> agv = store.getAgv(t.agvId());
        if (agv.isEmpty()) {
            return "AGV 상태 모름";
        }
        if (agv.get().commLost()) {
            return COMM_LOST;
        }
        if (stalled) {
            return "진행 없음";
        }
        return null;
    }
}
