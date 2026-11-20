package com.sfaas3.team3.alert.service;

import com.sfaas3.team3.alert.domain.Alert;
import com.sfaas3.team3.alert.domain.AlertLevel;
import com.sfaas3.team3.alert.domain.AlertNote;
import com.sfaas3.team3.alert.domain.AlertSettings;
import com.sfaas3.team3.alert.domain.AlertType;
import com.sfaas3.team3.alert.domain.TargetKind;
import com.sfaas3.team3.tracking.domain.AgvStatus;
import com.sfaas3.team3.tracking.domain.FmsTask;
import com.sfaas3.team3.tracking.service.CurrentStateStore;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * AGV 진행 없음(AGV_STALLED, T3-75) 판정. 순수 Java. 1초 판정(AlertService.evaluate)에서 불린다.
 *
 * 후보: 통신 정상 + 서 있음(driving=false) + order_id로 찾은 FMS 작업이 이 AGV에 배정돼 있고
 * 이동해야 하는 상태(ASSIGNED·TO_PICKUP·TO_DROPOFF) + 남은 노드를 앎.
 * - 규칙 ① 남은 노드 0: AGV는 주문을 끝냈는데 FMS는 이동을 기다림(작업 상태 불일치, 11/18 B04)
 * - 규칙 ② 남은 노드 있음: 경로 중간에서 섬(단순형, 위치 비교 없음)
 * 같은 후보(규칙·작업·작업 상태)가 판정 시간 동안 이어지면 WARNING으로 연다. 하나라도 바뀌면 해제하고 처음부터 센다.
 * 작업이 끝난 뒤의 대기는 모양이 같아서(남은 노드 0 + 서 있음) 작업이 끝나기 전일 때만 센다.
 */
public class AgvStallJudge {

    /** 이동해야 하는 작업 상태. LOADING·UNLOADING은 서 있는 게 정상, 끝난 작업은 다음 주문 대기 */
    static final Set<String> MOVING = Set.of("ASSIGNED", "TO_PICKUP", "TO_DROPOFF");

    private static final DateTimeFormatter HMS =
            DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT).withZone(ZoneId.of("Asia/Seoul"));

    private enum Rule { STATUS_MISMATCH, MID_ROUTE }

    /** 진행 없음 후보. 규칙·작업·작업 상태가 같으면 같은 후보다. since는 처음 본 시각 */
    private record Candidate(Rule rule, String taskId, String status, Instant since) {
        boolean sameAs(Candidate o) {
            return rule == o.rule && taskId.equals(o.taskId) && status.equals(o.status);
        }
    }

    private final AlertBook book;
    private final CurrentStateStore store;
    private final Duration stallAfter;
    private final double chargeEntryPct;
    // AGV별 후보 시작 시각. 싱글톤 빈 안의 공유 상태라 ConcurrentHashMap (AGENTS.md §5)
    private final Map<String, Candidate> candidates = new ConcurrentHashMap<>();

    public AgvStallJudge(AlertBook book, CurrentStateStore store, AlertSettings settings) {
        this.book = book;
        this.store = store;
        this.stallAfter = settings.agvStallAfter();
        this.chargeEntryPct = settings.chargeEntryPct();
    }

    /** 모든 AGV를 보고 바뀐 경보(열림·갱신·해제)를 돌려준다. book에는 넣지 않는다(저장 뒤 AlertService가 넣음) */
    public List<Alert> judge(Instant now) {
        List<Alert> changed = new ArrayList<>();
        for (AgvStatus s : store.allAgvs()) {
            judgeOne(s, now).ifPresent(changed::add);
        }
        return changed;
    }

    private Optional<Alert> judgeOne(AgvStatus s, Instant now) {
        Alert.Key key = key(s.agvId());
        FmsTask task = s.orderId() == null ? null : store.getTask(s.orderId()).orElse(null);
        Rule rule = rule(s, task);
        if (rule == null) { // 조건이 하나라도 깨짐(주행 재개, 작업 끝남, 통신 끊김 등) → 해제
            candidates.remove(s.agvId());
            return book.ensureCleared(key, now);
        }
        Candidate next = new Candidate(rule, task.taskId(), task.status(), now);
        Candidate prev = candidates.get(s.agvId());
        Optional<Alert> open = book.active(key);
        if (prev != null && !prev.sameAs(next)) { // 규칙·작업·작업 상태가 바뀜 → 해제하고 처음부터 센다
            candidates.put(s.agvId(), next);
            return book.ensureCleared(key, now);
        }
        if (prev == null) {
            // 재시작 복구·기준정보 반영 뒤에는 기록이 없다. 이미 열린 경보가 있으면 그 시작 시각(since_at)을 이어 쓴다
            prev = open.map(a -> new Candidate(rule, next.taskId(), next.status(), sinceOf(a))).orElse(next);
            candidates.put(s.agvId(), prev);
        }
        if (open.isEmpty() && Duration.between(prev.since(), now).compareTo(stallAfter) < 0) {
            return Optional.empty(); // 아직 판정 시간 전
        }
        // 시작 시각은 처음 본 시각으로 고정한다. 매 판정 같은 문구라 같은 상태면 저장·전송하지 않는다
        Instant since = open.map(this::sinceOf).orElse(prev.since());
        return book.ensureOpen(key, AlertLevel.WARNING, causes(s, task, since), actions(s, rule), since, now);
    }

    /** 열린 경보의 멈춤 시작 시각. since_at이 없으면(받은 적 없는 옛 행) 연 시각 − 판정 시간으로 어림한다 */
    Instant sinceOf(Alert open) {
        return open.sinceAt() != null ? open.sinceAt() : open.openedAt().minus(stallAfter);
    }

    /** 후보면 규칙, 아니면 null */
    private static Rule rule(AgvStatus s, FmsTask task) {
        if (s.commLost() || s.driving() || s.remainingNodes() == null || task == null) {
            return null; // 통신 끊김은 COMM_LOST가 맡는다. 남은 노드를 모르면(재시작 직후 등) 판단하지 않는다
        }
        if (!s.agvId().equals(task.agvId()) || !MOVING.contains(task.status())) {
            return null;
        }
        return s.remainingNodes() == 0 ? Rule.STATUS_MISMATCH : Rule.MID_ROUTE;
    }

    private static List<AlertNote> causes(AgvStatus s, FmsTask task, Instant since) {
        return List.of(new AlertNote(AlertType.AGV_STALLED.name(), s.agvId() + " 진행 없음: 위치 " + location(s)
                + ", 작업 " + task.taskId() + "(" + task.status() + "), " + HMS.format(since) + "부터 정지"));
    }

    /** 위에서부터 먼저 맞는 것 하나: 현장 확인 → 장애물 확인(규칙 ②) → FMS 담당 호출(규칙 ①) */
    private List<AlertNote> actions(AgvStatus s, Rule rule) {
        if (!s.errors().isEmpty() || s.batteryCharge() <= chargeEntryPct) {
            return List.of(new AlertNote(AgvCommLostNotes.FIELD_CHECK,
                    s.agvId() + " 현장 확인(" + location(s) + ")"));
        }
        if (rule == Rule.MID_ROUTE) {
            return List.of(new AlertNote(AlertNote.OBSTACLE_CHECK, s.agvId() + " 주변 장애물 확인"));
        }
        return List.of(new AlertNote(AlertNote.CALL_FMS, "FMS 담당 호출: " + s.agvId() + " 작업 상태 불일치"));
    }

    private static String location(AgvStatus s) {
        return s.lastNodeId() == null ? "모름" : s.lastNodeId();
    }

    static Alert.Key key(String agvId) {
        return new Alert.Key(AlertType.AGV_STALLED, TargetKind.AGV, agvId);
    }
}
