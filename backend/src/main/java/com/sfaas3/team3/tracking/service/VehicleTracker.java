package com.sfaas3.team3.tracking.service;

import com.sfaas3.team3.tracking.domain.MasterData;
import com.sfaas3.team3.tracking.domain.ProductionSummary;
import com.sfaas3.team3.tracking.domain.StepDef;
import com.sfaas3.team3.tracking.domain.StepRecord;
import com.sfaas3.team3.tracking.domain.Vehicle;
import com.sfaas3.team3.tracking.dto.VehicleEventMessage;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * 차량 등록과 공정 진행을 기록하고, 완료 대수·재공을 센다.
 * 순서가 뒤바뀐 이벤트도 거부하지 않고 ts 기준으로 기록한 뒤 "순서 이상"으로 표시한다 (decision D-008).
 */
class VehicleTracker {

    /** 이 공정의 END가 오면 완료로 본다. */
    private static final String LAST_STEP = "OUT";

    private volatile MasterData masterData; // 기준정보 반영 때 TrackingService가 바꾼다
    // 차량 상태는 저장소에 둔다. 지금은 메모리, 여러 대로 늘리면 Redis (decision D-049)
    private final CurrentStateStore store;

    VehicleTracker(MasterData masterData, CurrentStateStore store) {
        this.masterData = masterData;
        this.store = store;
    }

    void useMasterData(MasterData next) {
        this.masterData = next;
    }

    /** @return 반영한 뒤의 차량 (저장에 쓴다) */
    Vehicle apply(VehicleEventMessage m, Instant ts) {
        Vehicle current = store.getVehicle(m.bodyNo()).orElse(null);
        Vehicle next = switch (m.eventType()) {
            case "BODY_REGISTERED" -> current == null
                    ? Vehicle.registered(m.bodyNo(), m.spec(), m.planId(), m.planSeq(), ts)
                    : current.register(m.spec(), m.planId(), m.planSeq(), ts);
            case "STEP" -> step(current == null ? Vehicle.unregistered(m.bodyNo()) : current, m, ts);
            default -> throw new IllegalArgumentException("모르는 event_type: " + m.eventType());
        };
        store.putVehicle(next);
        return next;
    }

    private Vehicle step(Vehicle vehicle, VehicleEventMessage m, Instant ts) {
        String stepId = m.stepId();
        Optional<StepRecord> latest = vehicle.latestStep(stepId);
        int nextRound = latest.map(r -> r.round() + 1).orElse(1);

        // 새 회차는 그 공정이 END된 뒤에 다시 ARRIVE·START가 올 때만 만든다 (D-020 재작업, decision D-030)
        boolean ended = latest.isPresent() && latest.get().endedAt() != null;
        return switch (m.phase()) {
            case "ARRIVE" -> {
                if (latest.isEmpty() || ended) {
                    yield vehicle.addStep(StepRecord.arrived(stepId, nextRound, ts));
                }
                StepRecord last = latest.get();
                // START보다 늦게 도착한 ARRIVE: 같은 회차의 빈칸을 채운다. 이미 있으면 그대로 둔다
                yield last.arrivedAt() == null ? vehicle.replaceStep(last, last.withLateArrive(ts)) : vehicle;
            }
            case "START" -> {
                if (latest.isEmpty()) { // ARRIVE 없이 START
                    yield vehicle.addStep(StepRecord.started(stepId, 1, ts, true));
                }
                StepRecord last = latest.get();
                if (isLateStart(last, ts)) { // END보다 늦게 도착했지만 일은 END 전에 일어난 START
                    yield vehicle.replaceStep(last, last.withStart(ts));
                }
                if (!ended) { // END 전에 START가 또 옴: 새 회차가 아니다
                    yield vehicle;
                }
                yield vehicle.addStep(StepRecord.started(stepId, nextRound, ts, false)); // 재작업
            }
            case "END" -> {
                Vehicle endedVehicle = end(vehicle, latest, stepId, nextRound, m, ts);
                yield LAST_STEP.equals(stepId) ? endedVehicle.complete(ts) : endedVehicle;
            }
            default -> throw new IllegalArgumentException("모르는 phase: " + m.phase());
        };
    }

    /** START 칸이 비어 있고, END가 있다면 그보다 앞선 시각이면 같은 회차의 늦게 온 START다. */
    private static boolean isLateStart(StepRecord last, Instant ts) {
        return last.startedAt() == null && (last.endedAt() == null || !ts.isAfter(last.endedAt()));
    }

    private Vehicle end(Vehicle vehicle, Optional<StepRecord> latest, String stepId, int nextRound,
                        VehicleEventMessage m, Instant ts) {
        if (latest.isEmpty() || latest.get().endedAt() != null) { // 짝이 되는 ARRIVE·START가 없음
            return vehicle.addStep(StepRecord.endedOnly(stepId, nextRound, ts, m.result(), m.ngCode()));
        }
        StepRecord last = latest.get();
        boolean missingStart = hasStart(stepId) && last.startedAt() == null; // BF·OUT은 원래 START 없음
        return vehicle.replaceStep(last, last.withEnd(ts, m.result(), m.ngCode(), missingStart));
    }

    private boolean hasStart(String stepId) {
        return masterData.step(stepId).map(StepDef::hasStart).orElse(false);
    }

    Optional<Vehicle> find(String bodyNo) {
        return store.getVehicle(bodyNo);
    }

    List<Vehicle> all() {
        return store.allVehicles();
    }

    ProductionSummary summary() {
        List<Vehicle> all = store.allVehicles();
        long completed = all.stream().filter(Vehicle::completed).count();
        return new ProductionSummary(completed, all.size() - completed);
    }
}
