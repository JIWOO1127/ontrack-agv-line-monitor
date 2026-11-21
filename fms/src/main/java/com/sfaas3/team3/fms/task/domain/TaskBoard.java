package com.sfaas3.team3.fms.task.domain;

import com.sfaas3.team3.fms.task.domain.Plan.PlanItem;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * task 보관·상태 전이(S03). 순수 Java, 단일 writer 가정(호출 측이 직렬화), 시각은 주입된 {@link Clock}.
 *
 * <p>규칙
 * <ul>
 *   <li>계획 → 차 1대당 task 2건(leg 1: BF→셀, leg 2: 셀→검사)을 PLANNED 로 미리 만든다.
 *   <li>같은 plan_id 재수신은 새로 만들지 않고 덮어쓴다(이미 차가 연결·출발한 것은 그대로).
 *   <li>같은 차량 번호 이벤트가 두 번 와도 task 는 하나(연결·출발 모두 멱등).
 *   <li>출발 조건(안 A): leg 1 = 차가 BF 도착(STEP ARRIVE), leg 2 = 셀 단계 END 이고 result=OK(NG 면 대기).
 *   <li>AGV 한 대에 진행 중 task 는 하나.
 * </ul>
 */
public final class TaskBoard {

    /** 계획 반영 결과. ignored=true 면 아무것도 바뀌지 않았다(같은 내용 재수신 또는 오래된 version). */
    public record PlanResult(boolean ignored, List<Task> created, List<Task> updated, List<Task> cancelled) {}

    public static final String PHASE_ARRIVE = "ARRIVE";
    public static final String PHASE_END = "END";
    public static final String RESULT_OK = "OK";

    private final Clock clock;
    private final String bufferStation;
    private final String inspectionStation;
    private final Function<String, Optional<String>> nodeOfStation;
    /** 사양에 셀 단계가 있는가. false(CHASSIS)면 차 1대당 task 1건(BF → 검사)만 만든다. */
    private final Predicate<String> hasCellStage;

    private final Map<String, Task> tasks = new LinkedHashMap<>();
    private final Map<String, Task[]> units = new HashMap<>();
    private final Map<String, Plan> plans = new HashMap<>();
    private final Map<String, String> vehicleUnit = new HashMap<>();
    private final List<TaskEvent> events = new ArrayList<>();
    private final Set<Task> touched = new LinkedHashSet<>();
    /** 한 보고로 여러 단계를 건너뛸 때, 최종 단계 앞의 거친 단계 스냅샷(발행 순서대로). */
    private final List<Task> passedThrough = new ArrayList<>();
    private long eventSeq = 0;
    private final long startRevision;

    /**
     * 시작 시각(밀리초 epoch)을 revision 시작값으로 쓴다. 다음 시작 때는 지난 시간(ms)만큼 더 커서, 이전 실행이 한 task 를
     * 그 시간(ms)보다 적게 바꿨다면 새 값이 항상 더 크다. 초 단위(epoch초×1000)와 값의 크기는 같지만 같은 초 안의
     * 재시작도 구별한다. 약 1.8e12 라 DB bigint·JSON 정수·JavaScript 안전 정수(9e15) 안이다.
     * <b>시스템 시계가 뒤로 가면(NTP 보정 등) 이전 실행보다 작아질 수 있다.</b>
     */
    public static long startRevisionAt(Instant at) {
        return at.toEpochMilli();
    }

    public TaskBoard(Clock clock, String bufferStation, String inspectionStation,
            Function<String, Optional<String>> nodeOfStation) {
        this(clock, bufferStation, inspectionStation, nodeOfStation, spec -> true);
    }

    public TaskBoard(Clock clock, String bufferStation, String inspectionStation,
            Function<String, Optional<String>> nodeOfStation, Predicate<String> hasCellStage) {
        this(clock, bufferStation, inspectionStation, nodeOfStation, hasCellStage, 1);
    }

    /**
     * 재시작해도 OnTrack 이 같은 task_id 의 새 메시지를 받아 주려면 revision 이 이전 실행의 마지막 값보다 커야 한다
     * (OnTrack·DB 는 받은 것 이하의 revision 을 버린다). 실제 실행은 {@link #startRevisionAt(Instant)} 값을 넘긴다.
     *
     * @param startRevision 모든 task 의 첫 revision(기본 1). 첫 발행은 startRevision+1, 이후 바뀔 때마다 1씩 오른다
     */
    public TaskBoard(Clock clock, String bufferStation, String inspectionStation,
            Function<String, Optional<String>> nodeOfStation, Predicate<String> hasCellStage, long startRevision) {
        this.startRevision = startRevision;
        this.hasCellStage = hasCellStage;
        this.clock = clock;
        this.bufferStation = bufferStation;
        this.inspectionStation = inspectionStation;
        this.nodeOfStation = nodeOfStation;
    }

    // ------------------------------------------------------------------ 조회
    public Optional<Task> task(String taskId) {
        return Optional.ofNullable(tasks.get(taskId));
    }

    public List<Task> tasks() {
        return List.copyOf(tasks.values());
    }

    /** 배차 대기열: 출발 조건이 충족된 PLANNED. 우선순위↓, 예정 시각↑(없으면 뒤), plan, seq, unit, leg (순서 규칙은 가정). */
    public List<Task> readyTasks() {
        Comparator<Task> cmp = Comparator.comparingInt((Task t) -> -t.priority())
                .thenComparing(Task::plannedStart, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(Task::planId, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparingInt(Task::planSeq)
                .thenComparingInt(Task::unit).thenComparingInt(Task::leg).thenComparing(Task::taskId);
        return tasks.values().stream().filter(t -> t.status() == TaskStatus.PLANNED && t.ready()).sorted(cmp).toList();
    }

    public Set<String> busyAgvs() {
        Set<String> s = new HashSet<>();
        for (Task t : tasks.values()) {
            if (t.agvId() != null && t.holdsAgv()) {
                s.add(t.agvId());
            }
        }
        return s;
    }

    /** 통신이 끊겨 막힌 task(BLOCKED·AGV_LOST) 중 아직 싣기 전 단계(ASSIGNED·TO_PICKUP)였던 것. 재배정 후보 판정용. */
    public Optional<Task> lostPickupTaskOf(String agvId) {
        return tasks.values().stream().filter(t -> agvId.equals(t.agvId()) && t.status() == TaskStatus.BLOCKED
                && "AGV_LOST".equals(t.blockCause()) && (t.suspendedStatus() == TaskStatus.ASSIGNED
                        || t.suspendedStatus() == TaskStatus.TO_PICKUP)).findFirst();
    }

    /** 그 task 출발지(픽업)의 노드. */
    public Optional<String> pickupNodeOf(Task t) {
        return t.source() == null ? Optional.empty() : nodeOfStation.apply(t.source());
    }

    /** 그 task 도착지(하역)의 노드. */
    public Optional<String> dropoffNodeOf(Task t) {
        return t.destination() == null ? Optional.empty() : nodeOfStation.apply(t.destination());
    }

    /** 다른 AGV 에 넘겨도 된다고 판정한 BLOCKED task 로 표시한다. 상태는 그대로(후보가 없으면 BLOCKED 로 기다린다). */
    public boolean markReassignable(String taskId) {
        Task t = require(taskId);
        if (t.status() != TaskStatus.BLOCKED || t.reassignable()) {
            return false;
        }
        t.setReassignable(true);
        return true;
    }

    /** 재배정 대기 중인 task(배차 라운드에서 일반 대기열보다 먼저 본다). */
    public List<Task> reassignableTasks() {
        return tasks.values().stream().filter(t -> t.status() == TaskStatus.BLOCKED && t.reassignable())
                .sorted(Comparator.comparing(Task::taskId)).toList();
    }

    public Optional<Task> activeTaskOf(String agvId) {
        return tasks.values().stream().filter(t -> agvId.equals(t.agvId()) && t.holdsAgv()).findFirst();
    }

    /**
     * 다른 task 가 이미 차지했거나 곧 차지할 셀: leg 1 이 목적지로 잡았고 아직 차가 셀 안에 있거나 오는 중인 경우.
     * (설비 상태 `inUse` 와 합쳐서 "차 있으면 overflow" 판단에 쓴다.)
     */
    public Set<String> reservedCells() {
        Set<String> cells = new HashSet<>();
        for (Task[] u : units.values()) {
            if (u.length < 2) {
                continue; // 셀 단계 없음
            }
            Task l1 = u[0];
            Task l2 = u[1];
            if (l1.destination() == null) {
                continue;
            }
            boolean arriving = l1.holdsAgv();
            boolean inCell = l1.status() == TaskStatus.COMPLETED && switch (l2.status()) {
                case TO_DROPOFF, UNLOADING, COMPLETED, FAILED, CANCELLED -> false;
                default -> true;
            };
            if (arriving || inCell) {
                cells.add(l1.destination());
            }
        }
        return cells;
    }

    public List<TaskEvent> events() {
        return List.copyOf(events);
    }

    /** 건너뛴 중간 단계의 스냅샷. {@link #drainChanged} 의 최종 상태보다 먼저 발행한다. 호출하면 비워진다. */
    public List<Task> drainPassedThrough() {
        List<Task> out = List.copyOf(passedThrough);
        passedThrough.clear();
        return out;
    }

    /** 지난 호출 이후 바뀐 task(발행 대상). 호출하면 비워진다. */
    public List<Task> drainChanged() {
        List<Task> out = List.copyOf(touched);
        touched.clear();
        return out;
    }

    // ------------------------------------------------------------------ 계획
    public PlanResult applyPlan(Plan p) {
        Plan old = plans.get(p.planId());
        if (old != null && (p.version() < old.version() || p.equals(old))) {
            return new PlanResult(true, List.of(), List.of(), List.of());
        }
        plans.put(p.planId(), p);
        List<Task> created = new ArrayList<>();
        List<Task> updated = new ArrayList<>();
        List<Task> cancelled = new ArrayList<>();
        Set<String> keep = new HashSet<>();

        for (PlanItem it : p.items()) {
            for (int u = 1; u <= it.qty(); u++) {
                String uk = p.planId() + "|" + it.seq() + "|" + u;
                keep.add(uk);
                Task[] pair = units.get(uk);
                boolean cell = hasCellStage.test(it.spec());
                if (pair == null) {
                    Task l1 = new Task(p.planId(), it.seq(), u, 1, it.spec(), it.priority(), it.plannedStart(),
                            bufferStation, cell ? null : inspectionStation, startRevision);
                    Task[] made = cell
                            ? new Task[] {l1, new Task(p.planId(), it.seq(), u, 2, it.spec(), it.priority(),
                                    it.plannedStart(), null, inspectionStation, startRevision)}
                            : new Task[] {l1};
                    units.put(uk, made);
                    for (Task t : made) {
                        tasks.put(t.taskId(), t);
                        emit(t, "TASK_PLANNED", null, "plan=" + p.planId() + " seq=" + it.seq() + " unit=" + u);
                        created.add(t);
                    }
                } else if (modifiable(pair) && pair.length == (cell ? 2 : 1) && differs(pair[0], it)) {
                    for (Task t : pair) {
                        t.setSpec(it.spec());
                        t.setPriority(it.priority());
                        t.setPlannedStart(it.plannedStart());
                        emit(t, "TASK_UPDATED", t.status(), "plan overwritten v" + p.version());
                        updated.add(t);
                    }
                }
            }
        }
        for (Map.Entry<String, Task[]> e : new ArrayList<>(units.entrySet())) {
            Task[] pair = e.getValue();
            if (pair[0].planId().equals(p.planId()) && !keep.contains(e.getKey()) && modifiable(pair)) {
                for (Task t : pair) {
                    TaskStatus from = t.status();
                    t.setStatus(TaskStatus.CANCELLED);
                    emit(t, "TASK_CANCELLED", from, "removed by plan v" + p.version());
                    cancelled.add(t);
                }
            }
        }
        return new PlanResult(false, created, updated, cancelled);
    }

    /** 아직 차가 연결·출발하지 않은 unit 만 계획 변경으로 바꾼다. */
    private static boolean modifiable(Task[] pair) {
        if (pair[0].vehicleNo() != null) {
            return false;
        }
        for (Task t : pair) {
            if (t.status() != TaskStatus.PLANNED || t.ready()) {
                return false;
            }
        }
        return true;
    }

    private static boolean differs(Task t, PlanItem it) {
        return !Objects.equals(t.spec(), it.spec()) || t.priority() != it.priority()
                || !Objects.equals(t.plannedStart(), it.plannedStart());
    }

    // ------------------------------------------------------------------ 키트 공급
    /**
     * 재고 부족으로 키트 공급 task 를 만든다. 출발 조건은 이미 충족(ready)이다.
     *
     * <p>같은 셀·키트에 끝나지 않은 KIT_SUPPLY 가 있으면 만들지 않는다. task_id 는 이 요청을 일으킨 이벤트의 시각에서
     * 만들어, 같은 이벤트를 다시 처리해도(재시작 뒤 포함) 같은 id 라서 두 번 만들지 않는다.
     *
     * @return 만들었으면 그 task, 이미 진행 중이거나 같은 id 가 있으면 empty
     */
    public Optional<Task> requestKitSupply(String zone, String kitCode, int qty, java.time.Instant eventTs,
            String source, String destination) {
        boolean open = tasks.values().stream().anyMatch(t -> t.type() == TaskType.KIT_SUPPLY
                && zone.equals(t.kitZone()) && kitCode.equals(t.kitCode()) && !t.status().isTerminal());
        String id = "SUP-" + zone + "-" + kitCode + "-" + eventTs.toEpochMilli();
        if (open || tasks.containsKey(id)) {
            return Optional.empty();
        }
        Task t = new Task(id, zone, kitCode, qty, source, destination, startRevision);
        tasks.put(id, t);
        emit(t, "KIT_SUPPLY_REQUESTED", null, "zone=" + zone + " kit=" + kitCode + " qty=" + qty);
        return Optional.of(t);
    }

    // ------------------------------------------------------------------ 차량 이벤트
    /**
     * BODY_REGISTERED: 차체 번호를 task 에 붙인다. `plan_id` + `plan_seq` 로 찾는 것은 가정(§6.3).
     * 같은 차량 번호를 다시 받으면 아무것도 바꾸지 않고 기존 leg 1 을 돌려준다(task 하나).
     *
     * @return 연결된 leg 1 task, 맞는 PLANNED unit 이 없으면 empty
     */
    public Optional<Task> registerBody(String planId, int planSeq, String vehicleNo) {
        String known = vehicleUnit.get(vehicleNo);
        if (known != null) {
            return Optional.of(units.get(known)[0]);
        }
        for (int u = 1;; u++) {
            Task[] pair = units.get(planId + "|" + planSeq + "|" + u);
            if (pair == null) {
                return Optional.empty();
            }
            if (pair[0].vehicleNo() == null && pair[0].status() == TaskStatus.PLANNED) {
                for (Task t : pair) {
                    t.setVehicleNo(vehicleNo);
                    emit(t, "VEHICLE_LINKED", t.status(), "vehicle=" + vehicleNo);
                }
                vehicleUnit.put(vehicleNo, pair[0].unitKey());
                return Optional.of(pair[0]);
            }
        }
    }

    /**
     * STEP 이벤트로 출발 조건을 판단한다. 같은 이벤트가 두 번 와도 한 번만 반응한다.
     *
     * @return 이번 호출로 출발 조건이 충족된 task
     */
    public List<Task> onStep(String vehicleNo, String stepId, String phase, String result) {
        String uk = vehicleUnit.get(vehicleNo);
        if (uk == null) {
            return List.of();
        }
        Task[] pair = units.get(uk);
        List<Task> released = new ArrayList<>();
        if (stepId.equals(bufferStation) && PHASE_ARRIVE.equals(phase) && release(pair[0])) {
            released.add(pair[0]);
        }
        String cell = pair[0].destination();
        if (pair.length > 1 && cell != null && stepId.equals(cell) && PHASE_END.equals(phase)
                && RESULT_OK.equals(result)) {
            pair[1].setSource(cell);
            if (release(pair[1])) {
                released.add(pair[1]);
            }
        }
        return released;
    }

    private boolean release(Task t) {
        if (t.status() != TaskStatus.PLANNED || t.ready()) {
            return false;
        }
        t.setReady(true);
        emit(t, "TASK_RELEASED", t.status(), "ready for dispatch");
        return true;
    }

    // ------------------------------------------------------------------ 배정 / 진행
    /**
     * 준비된 task 를 AGV 에 배정한다.
     *
     * @param destination leg 1 은 선택된 셀(스테이션 ID), leg 2 는 null
     */
    public Task assign(String taskId, String agvId, String destination) {
        Task t = require(taskId);
        if (t.status() == TaskStatus.BLOCKED && t.reassignable()) {
            return reassign(t, agvId);
        }
        if (t.status() != TaskStatus.PLANNED || !t.ready()) {
            throw new IllegalStateException(taskId + ": 출발 조건이 충족된 PLANNED 만 배정 가능 (" + t.status() + ")");
        }
        if (busyAgvs().contains(agvId)) {
            throw new IllegalStateException(agvId + ": 이미 진행 중인 task 가 있다");
        }
        Task[] pair = t.type() == TaskType.KIT_SUPPLY ? null : units.get(t.unitKey());
        if (pair == null) {
            // 키트 공급: 출발지(키팅대)·도착지(셀 남쪽 도킹)가 만들 때 정해져 있다
        } else if (pair.length == 1) {
            // 셀 단계가 없는 사양: 도착(검사)이 이미 정해져 있다
        } else if (t.leg() == 1) {
            if (destination == null) {
                throw new IllegalArgumentException(taskId + ": leg 1 은 목적 셀이 필요하다");
            }
            t.setDestination(destination);
            pair[1].setSource(destination);
            emit(pair[1], "TASK_UPDATED", pair[1].status(), "source=" + destination);
        } else if (t.source() == null) {
            throw new IllegalStateException(taskId + ": leg 2 의 출발 셀을 모른다");
        }
        t.setAgvId(agvId);
        transition(t, TaskStatus.ASSIGNED, "TASK_ASSIGNED", "agv=" + agvId);
        return t;
    }

    /** 통신이 끊긴 AGV 의 task 를 다른 AGV 에 넘긴다. 목적지는 이미 정해져 있다. 같은 AGV 로는 넘기지 않는다. */
    private Task reassign(Task t, String agvId) {
        if (agvId.equals(t.agvId())) {
            throw new IllegalStateException(t.taskId() + ": 끊긴 AGV 에 다시 배정할 수 없다");
        }
        if (busyAgvs().contains(agvId)) {
            throw new IllegalStateException(agvId + ": 이미 진행 중인 task 가 있다");
        }
        String prev = t.agvId();
        t.reassignTo(agvId);
        t.setSuspendedStatus(null);
        t.setBlockCause(null);
        transition(t, TaskStatus.ASSIGNED, "TASK_REASSIGNED", "from=" + prev + " to=" + agvId);
        return t;
    }

    /**
     * 관제 요원의 수동 재배정(§3.10). 기존 AGV 의 취소 확인이 끝났거나(BLOCKED·ORDER_CANCELLED) 끊긴 AGV 의 4-1 조건을
     * 만족해 재배정 대기 중인(BLOCKED·reassignable) task 만 받는다. 목적지는 이미 정해져 있어 그대로 둔다.
     * orderUpdateId 는 올라가고, 새 AGV 는 이미 진행 중인 task 가 없어야 한다.
     */
    public Task manualReassign(String taskId, String agvId) {
        Task t = require(taskId);
        if (t.status() != TaskStatus.BLOCKED || !(t.reassignable() || "ORDER_CANCELLED".equals(t.blockCause()))) {
            throw new IllegalStateException(taskId + ": 수동 재배정은 취소가 끝났거나 재배정 대기 중인 BLOCKED 만 가능 ("
                    + t.status() + "/" + t.blockCause() + ")");
        }
        t.setReassignable(true);
        return reassign(t, agvId);
    }

    /**
     * 셀 고장으로 도착지를 바꾼다(T3-27). 현재 AGV 의 취소가 확인되어 BLOCKED(ORDER_CANCELLED) 인 task 를 새 도착지로
     * 되돌려 보낸다: 도착지·leg 2 출발지를 바꾸고 orderUpdateId 를 올리며 막히기 전 단계로 되돌린다. AGV 는 그대로다.
     */
    public Task redirectToCell(String taskId, String newCell, TaskStatus resumeAs) {
        Task t = require(taskId);
        if (t.status() != TaskStatus.BLOCKED || t.suspendedStatus() == null) {
            throw new IllegalStateException(taskId + ": 취소가 끝나 막힌 task 만 도착지를 바꿀 수 있다 (" + t.status() + ")");
        }
        String old = t.destination();
        t.setDestination(newCell);
        Task[] pair = units.get(t.unitKey());
        if (pair != null && pair.length > 1 && t.leg() == 1) {
            pair[1].setSource(newCell);
            emit(pair[1], "TASK_UPDATED", pair[1].status(), "source=" + newCell);
        }
        t.bumpOrderUpdateId();
        TaskStatus back = resumeAs != null ? resumeAs : t.suspendedStatus();
        t.setSuspendedStatus(null);
        t.setBlockCause(null);
        transition(t, back, "TASK_CELL_REASSIGNED", "destination " + old + " -> " + newCell);
        return t;
    }

    /** BLOCKED 인 task 의 막힌 이유를 바꿔 다시 내보낸다(상태·단계는 그대로). */
    public Task setBlockCause(String taskId, String cause) {
        Task t = require(taskId);
        if (t.status() == TaskStatus.BLOCKED && !cause.equals(t.blockCause())) {
            t.setBlockCause(cause);
            emit(t, "TASK_BLOCK_CAUSE", t.status(), cause);
        }
        return t;
    }

    /** 이 AGV 의 진행 중 task 를 이유를 달아 BLOCKED 로 둔다(이미 BLOCKED 면 그대로). */
    public List<Task> blockTask(String taskId, String cause) {
        Task t = require(taskId);
        if (!TaskStatus.RUNNING.contains(t.status())) {
            return List.of();
        }
        t.setSuspendedStatus(t.status());
        t.setBlockCause(cause);
        transition(t, TaskStatus.BLOCKED, "TASK_BLOCKED", cause);
        return List.of(t);
    }

    /**
     * AGV 보고로 진행 단계를 한 칸 옮긴다(보고 한 번에 한 단계). <b>가정(A-PRG)</b>: order 의 pick/drop 액션 상태를
     * 아직 모르므로 위치(lastNodeId)·주행 여부·order 완료 여부로 추정한다.
     * ASSIGNED→TO_PICKUP(order 수락) → LOADING(출발지 노드 도착·정지) → TO_DROPOFF(주행 시작) →
     * UNLOADING(도착지 노드 도착·정지) → COMPLETED(order 완료).
     *
     * @return 상태가 바뀐 task
     */
    public Optional<Task> onAgvProgress(AgvProgress p) {
        Optional<Task> active = activeTaskOf(p.agvId());
        if (active.isEmpty()) {
            return Optional.empty();
        }
        Task t = active.get();
        if (!t.taskId().equals(p.orderId())) {
            return Optional.empty(); // 다른(오래된) order 의 보고
        }
        String srcNode = t.source() == null ? null : nodeOfStation.apply(t.source()).orElse(null);
        String dstNode = t.destination() == null ? null : nodeOfStation.apply(t.destination()).orElse(null);
        // 적재물(loadIds)을 아는 보고는 빠진 중간 보고를 건너 단계를 앞으로만 보정한다(되돌아가지 않는다).
        // 근거: orderId 일치 + 기대 적재물(차체 body_no, 없으면 task_id) 탑재 + 픽업 노드를 지남(nodeStates 에 없음).
        boolean known = p.loadIds() != null;
        boolean loadedOk = known && p.loadIds().contains(expectedLoad(t));
        boolean passedPickup = srcNode != null && p.pendingNodes() != null && !p.pendingNodes().contains(srcNode);
        boolean changed = false;
        if (t.status() == TaskStatus.ASSIGNED) {
            step(t, changed, TaskStatus.TO_PICKUP, "TO_PICKUP", "order accepted");
            changed = true;
            if (!known) {
                return Optional.of(t);
            }
        }
        if (known && (t.status() == TaskStatus.TO_PICKUP || t.status() == TaskStatus.LOADING)
                && !p.loadIds().isEmpty() && !loadedOk) {
            // 다른 차체/적재물을 실었다(잘못된 셀 픽업 등): 보정하지 않고 막힘 사유로 남긴다
            t.setSuspendedStatus(t.status());
            t.setBlockCause("LOAD_MISMATCH");
            transition(t, TaskStatus.BLOCKED, "TASK_BLOCKED", "LOAD_MISMATCH loads=" + p.loadIds());
            return Optional.of(t);
        }
        if (t.status() == TaskStatus.TO_PICKUP) {
            if (!p.driving() && srcNode != null && srcNode.equals(p.lastNodeId())) {
                step(t, changed, TaskStatus.LOADING, "PICKUP_STARTED", "at " + srcNode);
                changed = true;
            } else if (loadedOk && passedPickup) {
                step(t, changed, TaskStatus.LOADING, "PICKUP_STARTED", "load aboard, passed " + srcNode);
                changed = true;
            }
        }
        if (t.status() == TaskStatus.LOADING) {
            if (p.driving()) {
                step(t, changed, TaskStatus.TO_DROPOFF, "PICKUP_COMPLETED", "departed");
                changed = true;
            } else if (loadedOk && passedPickup) {
                step(t, changed, TaskStatus.TO_DROPOFF, "PICKUP_COMPLETED", "load aboard, passed " + srcNode);
                changed = true;
            }
        }
        if (t.status() == TaskStatus.TO_DROPOFF && !p.driving() && dstNode != null && dstNode.equals(p.lastNodeId())) {
            step(t, changed, TaskStatus.UNLOADING, "UNLOADING_STARTED", "at " + dstNode);
            changed = true;
        }
        if (t.status() == TaskStatus.UNLOADING && p.orderFinished() && !p.driving() && dstNode != null
                && dstNode.equals(p.lastNodeId()) && (!known || p.loadIds().isEmpty())) {
            step(t, changed, TaskStatus.COMPLETED, "TASK_COMPLETED", "order finished");
            changed = true;
        }
        return changed ? Optional.of(t) : Optional.empty();
    }

    /** 이미 이번 보고에서 한 번 옮겼다면 그 상태를 스냅샷으로 남기고 다음 단계로 옮긴다. */
    private void step(Task t, boolean movedAlready, TaskStatus to, String type, String detail) {
        if (movedAlready) {
            passedThrough.add(new Task(t));
        }
        transition(t, to, type, detail);
    }

    /** 차체의 loadId 는 body_no, 없으면 task_id(interface.md §3.9 loads). */
    private static String expectedLoad(Task t) {
        return t.vehicleNo() != null ? t.vehicleNo() : t.taskId();
    }

    /** AGV 통신 끊김 등으로 막힘. 진행 중이던 task 를 BLOCKED 로(원래 단계는 보존). 재배정(S06)은 나중 범위. */
    public List<Task> block(String agvId, String cause) {
        List<Task> changed = new ArrayList<>();
        for (Task t : tasks.values()) {
            if (agvId.equals(t.agvId()) && TaskStatus.RUNNING.contains(t.status())) {
                t.setSuspendedStatus(t.status());
                t.setBlockCause(cause);
                transition(t, TaskStatus.BLOCKED, "TASK_BLOCKED", cause);
                changed.add(t);
            }
        }
        return changed;
    }

    /** 같은 원인으로 막힌 task 를 원래 단계로 되돌린다. */
    public List<Task> resume(String agvId, String cause) {
        List<Task> changed = new ArrayList<>();
        for (Task t : tasks.values()) {
            if (agvId.equals(t.agvId()) && t.status() == TaskStatus.BLOCKED && cause.equals(t.blockCause())) {
                TaskStatus back = t.suspendedStatus();
                t.setSuspendedStatus(null);
                t.setBlockCause(null);
                t.setReassignable(false);
                transition(t, back, "TASK_RESUMED", cause);
                changed.add(t);
            }
        }
        return changed;
    }

    /** 취소는 아직 출발하지 않은 PLANNED 만. */
    public Task cancel(String taskId) {
        Task t = require(taskId);
        if (t.status() != TaskStatus.PLANNED) {
            throw new IllegalStateException(taskId + ": PLANNED 만 취소 가능 (" + t.status() + ")");
        }
        transition(t, TaskStatus.CANCELLED, "TASK_CANCELLED", "cancelled");
        return t;
    }

    public Task fail(String taskId, String reason) {
        Task t = require(taskId);
        if (t.status().isTerminal()) {
            throw new IllegalStateException(taskId + ": 종료 상태 " + t.status());
        }
        transition(t, TaskStatus.FAILED, "TASK_FAILED", reason);
        return t;
    }

    /**
     * 남은 시간(eta_s)만 달라져 같은 task 를 다시 내보내야 할 때 부른다. 상태는 그대로 두고 revision 을 올려서
     * OnTrack 이 "받은 것 이하의 revision 은 반영하지 않는다"는 규칙으로 이 갱신을 버리지 않게 한다.
     */
    /** order 를 갱신해 보낼 때마다 올리는 task 의 orderUpdateId(재배정과 같은 하나의 단조 증가 값, T3-42). */
    public int nextOrderUpdateId(String taskId) {
        Task t = require(taskId);
        t.bumpOrderUpdate();
        return t.orderUpdateId();
    }

    public void markEtaChanged(String taskId) {
        Task t = require(taskId);
        emit(t, "ETA_UPDATED", t.status(), "eta_s changed");
    }

    // ------------------------------------------------------------------ 내부
    private Task require(String taskId) {
        Task t = tasks.get(taskId);
        if (t == null) {
            throw new IllegalArgumentException("없는 task: " + taskId);
        }
        return t;
    }

    private void transition(Task t, TaskStatus to, String type, String detail) {
        TaskStatus from = t.status();
        t.setStatus(to);
        if (to == TaskStatus.LOADING) {
            t.setLoadingStartedAt(clock.instant());
        }
        emit(t, type, from, detail);
    }

    private void emit(Task t, String type, TaskStatus from, String detail) {
        t.bump();
        events.add(new TaskEvent(++eventSeq, t.taskId(), type, from, t.status(), clock.instant(), detail));
        touched.add(t);
    }
}
