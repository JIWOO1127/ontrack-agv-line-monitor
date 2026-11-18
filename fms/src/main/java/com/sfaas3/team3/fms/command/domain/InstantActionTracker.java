package com.sfaas3.team3.fms.command.domain;

import com.sfaas3.team3.fms.fleet.domain.FleetRegistry.ActionResult;
import com.sfaas3.team3.fms.fleet.domain.FleetRegistry.AgvReport;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * FMS 가 AGV 로 보낸 instantActions(정지·재개·취소)를 actionId 별로 추적하고 결과를 판정한다. 순수 Java.
 *
 * <p>근거: AGV 시뮬레이터 연동 안내(docs/design/agv-instant-actions.md, VDA 5050 2.1.0).
 * <ul>
 *   <li>결과는 해당 AGV state.actionStates 에서 <b>보낸 actionId 로만</b> 찾는다. 과거 다른 액션의 FINISHED 나
 *       driving=false 만으로 성공을 판단하지 않는다.
 *   <li>startPause=정지, stopPause=재개. FINISHED 이고 state.paused 가 맞아야 성공.
 *   <li>cancelOrder 는 FINISHED + orderId 가 취소 대상과 같고 driving=false, nodeStates·edgeStates 가 비었을 때 성공.
 *       RUNNING 이면 기다린다. FAILED(+noOrderToCancel)는 실패. orderId='' 를 완료 조건으로 쓰지 않는다.
 *   <li>응답이 {@code timeout} 안에 안 오면 TIMED_OUT(취소 불명). 새 actionId 로 자동 재시도하지 않는다.
 * </ul>
 */
public final class InstantActionTracker {

    public enum ActionType {
        START_PAUSE("startPause"), STOP_PAUSE("stopPause"), CANCEL_ORDER("cancelOrder");

        private final String wire;

        ActionType(String wire) {
            this.wire = wire;
        }

        /** VDA 5050 actionType 문자열. */
        public String wire() {
            return wire;
        }
    }

    /** PENDING: 응답 전. RUNNING: AGV 가 하는 중(취소: 다음 노드까지). 나머지는 끝난 상태. */
    public enum Status {
        PENDING, RUNNING, SUCCEEDED, FAILED, TIMED_OUT;

        public boolean done() {
            return this == SUCCEEDED || this == FAILED || this == TIMED_OUT;
        }
    }

    public static final String NO_ORDER_TO_CANCEL = "NO_ORDER_TO_CANCEL";
    public static final String ACTION_FAILED = "ACTION_FAILED";
    public static final String ORDER_MISMATCH = "ORDER_MISMATCH";
    public static final String PAUSE_STATE_MISMATCH = "PAUSE_STATE_MISMATCH";
    public static final String NO_RESPONSE = "NO_RESPONSE";

    /**
     * @param orderId  취소 대상 order(task_id). 정지·재개는 null
     * @param reason   실패·타임아웃 이유(성공이면 null)
     * @param loaded   취소가 끝났을 때 AGV 가 적재물을 싣고 있었나(취소 성공일 때만 의미)
     */
    public record Command(String actionId, String agvId, ActionType type, String orderId, Instant sentAt,
                          Status status, String reason, boolean loaded) {
        Command with(Status s, String why, boolean load) {
            return new Command(actionId, agvId, type, orderId, sentAt, s, why, load);
        }
    }

    private static final int KEEP_DONE = 200;

    private final Duration timeout;
    private final Map<String, Command> commands = new LinkedHashMap<>();

    public InstantActionTracker(Duration timeout) {
        this.timeout = timeout;
    }

    public Duration timeout() {
        return timeout;
    }

    /** 새 명령을 기록한다. actionId 는 새 UUID(과거 값을 다시 쓰지 않는다). */
    public Command issue(String agvId, ActionType type, String orderId, Instant now) {
        String id = type.wire() + "-" + UUID.randomUUID();
        Command c = new Command(id, agvId, type, orderId, now, Status.PENDING, null, false);
        commands.put(id, c);
        trim();
        return c;
    }

    public Optional<Command> command(String actionId) {
        return Optional.ofNullable(commands.get(actionId));
    }

    public List<Command> commands() {
        return List.copyOf(commands.values());
    }

    /** 이 AGV 에서 아직 끝나지 않은 같은 종류의 명령(같은 일을 두 번 보내지 않으려고 본다). */
    public Optional<Command> open(String agvId, ActionType type) {
        return commands.values().stream()
                .filter(c -> c.agvId().equals(agvId) && c.type() == type && !c.status().done()).findFirst();
    }

    /** 이 AGV 의 끝나지 않은 취소(있으면 그 order 의 진행 판정을 미뤄야 한다). */
    public Optional<Command> openCancel(String agvId) {
        return open(agvId, ActionType.CANCEL_ORDER);
    }

    /**
     * AGV state 를 반영한다.
     *
     * @return 이번 보고로 상태가 바뀐 명령(끝났거나 PENDING→RUNNING)
     */
    public List<Command> onReport(AgvReport r, Instant now) {
        List<Command> changed = new ArrayList<>();
        for (Command c : List.copyOf(commands.values())) {
            if (!c.agvId().equals(r.agvId()) || c.status().done()) {
                continue;
            }
            ActionResult a = r.actions().stream().filter(x -> x.actionId().equals(c.actionId())).findFirst()
                    .orElse(null);
            if (a == null) {
                continue; // 아직 응답 없음
            }
            if (!c.type().wire().equals(a.actionType())) {
                replace(changed, c.with(Status.FAILED, ACTION_FAILED, false)); // 같은 ID 에 다른 종류가 왔다
                continue;
            }
            switch (a.status()) {
                case "FAILED" -> replace(changed, c.with(Status.FAILED,
                        "noOrderToCancel".equals(a.errorType()) ? NO_ORDER_TO_CANCEL : ACTION_FAILED, false));
                case "FINISHED" -> judgeFinished(c, r, changed);
                case "RUNNING", "INITIALIZING", "PAUSED" -> {
                    if (c.status() == Status.PENDING) {
                        replace(changed, c.with(Status.RUNNING, null, false));
                    }
                }
                default -> { /* WAITING 등: 그대로 기다린다 */ }
            }
        }
        return changed;
    }

    private void judgeFinished(Command c, AgvReport r, List<Command> changed) {
        switch (c.type()) {
            case START_PAUSE -> replace(changed, r.paused() ? c.with(Status.SUCCEEDED, null, false)
                    : c.with(Status.FAILED, PAUSE_STATE_MISMATCH, false));
            case STOP_PAUSE -> replace(changed, !r.paused() ? c.with(Status.SUCCEEDED, null, false)
                    : c.with(Status.FAILED, PAUSE_STATE_MISMATCH, false));
            case CANCEL_ORDER -> {
                if (r.orderId() == null || !r.orderId().equals(c.orderId())) {
                    replace(changed, c.with(Status.FAILED, ORDER_MISMATCH, false));
                } else if (r.driving() || !r.routeEmpty()) {
                    // FINISHED 라고 했지만 아직 움직이거나 남은 경로가 있다: 완료로 확정하지 않고 다음 보고를 기다린다
                    if (c.status() == Status.PENDING) {
                        replace(changed, c.with(Status.RUNNING, null, false));
                    }
                } else {
                    replace(changed, c.with(Status.SUCCEEDED, null, r.loaded()));
                }
            }
        }
    }

    /** 응답이 시간 안에 안 온 명령을 TIMED_OUT 으로. */
    public List<Command> expire(Instant now) {
        List<Command> changed = new ArrayList<>();
        for (Command c : List.copyOf(commands.values())) {
            if (!c.status().done() && Duration.between(c.sentAt(), now).compareTo(timeout) > 0) {
                replace(changed, c.with(Status.TIMED_OUT, NO_RESPONSE, false));
            }
        }
        return changed;
    }

    private void replace(List<Command> changed, Command next) {
        commands.put(next.actionId(), next);
        changed.add(next);
    }

    private void trim() {
        if (commands.size() <= KEEP_DONE) {
            return;
        }
        var it = commands.values().iterator();
        while (commands.size() > KEEP_DONE && it.hasNext()) {
            if (it.next().status().done()) {
                it.remove();
            }
        }
    }
}
