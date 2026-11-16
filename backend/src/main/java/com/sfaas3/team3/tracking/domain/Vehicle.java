package com.sfaas3.team3.tracking.domain;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * 차량 한 대의 현재 상태와 공정 기록. 바뀌지 않는 값이다.
 * 바뀔 때마다 새 Vehicle을 만들어 Map에 통째로 넣는다. 그래서 읽는 쪽이 반쯤 바뀐 값을 보지 않는다.
 *
 * @param stepBeforeRegistration 등록(BODY_REGISTERED)보다 STEP이 먼저 왔는가 (순서 이상)
 */
public record Vehicle(
        String bodyNo,
        String spec,
        String planId,
        Integer planSeq,
        Instant registeredAt,
        List<StepRecord> steps,
        Instant completedAt,
        boolean stepBeforeRegistration) {

    public Vehicle {
        steps = List.copyOf(steps);
    }

    public static Vehicle registered(String bodyNo, String spec, String planId, Integer planSeq, Instant ts) {
        return new Vehicle(bodyNo, spec, planId, planSeq, ts, List.of(), null, false);
    }

    /** 등록 전에 STEP이 온 차량. 사양 등은 등록 메시지가 오면 채운다. */
    public static Vehicle unregistered(String bodyNo) {
        return new Vehicle(bodyNo, null, null, null, null, List.of(), null, true);
    }

    public boolean completed() {
        return completedAt != null;
    }

    /** 같은 공정을 두 번 이상 거쳤는가. 회차는 START 수로 센다 (decision D-020). */
    public boolean reworked() {
        return steps.stream().anyMatch(s -> s.round() > 1);
    }

    public boolean outOfOrder() {
        return stepBeforeRegistration || steps.stream().anyMatch(StepRecord::outOfOrder);
    }

    /** 늦게 온 등록 메시지로 사양 등을 채운다. 공정 기록과 순서 이상 표시는 그대로 둔다. */
    public Vehicle register(String spec, String planId, Integer planSeq, Instant ts) {
        return new Vehicle(bodyNo, spec, planId, planSeq, ts, steps, completedAt, stepBeforeRegistration);
    }

    /** 이 공정의 가장 최근 회차 기록. */
    public Optional<StepRecord> latestStep(String stepId) {
        for (int i = steps.size() - 1; i >= 0; i--) {
            if (steps.get(i).stepId().equals(stepId)) {
                return Optional.of(steps.get(i));
            }
        }
        return Optional.empty();
    }

    public Vehicle addStep(StepRecord step) {
        List<StepRecord> next = new ArrayList<>(steps);
        next.add(step);
        return withSteps(next);
    }

    public Vehicle replaceStep(StepRecord old, StepRecord updated) {
        List<StepRecord> next = new ArrayList<>(steps);
        next.set(next.lastIndexOf(old), updated);
        return withSteps(next);
    }

    public Vehicle complete(Instant ts) {
        return new Vehicle(bodyNo, spec, planId, planSeq, registeredAt, steps, ts, stepBeforeRegistration);
    }

    private Vehicle withSteps(List<StepRecord> next) {
        return new Vehicle(bodyNo, spec, planId, planSeq, registeredAt, next, completedAt, stepBeforeRegistration);
    }
}
