package com.sfaas3.team3.fms.dispatch.domain;

import com.sfaas3.team3.fms.cell.domain.CellSelector;
import com.sfaas3.team3.fms.cell.domain.CellSelector.CellChoice;
import com.sfaas3.team3.fms.cell.domain.CellSelector.CellStatus;
import com.sfaas3.team3.fms.cell.domain.CellSelector.Reason;
import com.sfaas3.team3.fms.fleet.domain.FleetRegistry;
import com.sfaas3.team3.fms.fleet.domain.FleetRegistry.AgvSnapshot;
import com.sfaas3.team3.fms.masterdata.domain.MasterData;
import com.sfaas3.team3.fms.masterdata.domain.MasterData.AgvProfile;
import com.sfaas3.team3.fms.masterdata.domain.MasterData.AgvType;
import com.sfaas3.team3.fms.masterdata.domain.MasterData.SpecRule;
import com.sfaas3.team3.fms.route.domain.Route;
import com.sfaas3.team3.fms.route.domain.RouteException;
import com.sfaas3.team3.fms.route.domain.RouteFinder;
import com.sfaas3.team3.fms.task.domain.Task;
import com.sfaas3.team3.fms.task.domain.TaskBoard;
import com.sfaas3.team3.fms.task.domain.TaskStatus;
import com.sfaas3.team3.fms.task.domain.TaskType;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

/**
 * 준비된 task → 쉬는 차체 AGV 중 <b>가장 가까운 것</b>(S04). 순수 Java.
 *
 * <p>가까움 = AGV 의 현재 노드(lastNodeId)에서 task 출발지 노드까지 최단 경로 길이(그 AGV 의 통로망 안에서).
 * 동률이면 AGV ID 사전순. 쉬는 AGV 가 없거나 경로가 없으면 task 는 대기(실패 아님)로 남는다.
 *
 * <p>키트 공급(KIT_SUPPLY)은 쉬는 부품 AGV(PARTS)에게, 차체 운반(BODY_TRANSFER)은 쉬는 차체 AGV 에게만 준다.
 * 키트 task 는 출발지(키팅대)와 도착지(셀 남쪽 도킹)가 정해져 있어 셀 선택을 하지 않는다.
 *
 * <p>가정: 차체 AGV(BODY)는 leg 1·2 모두 맡을 수 있다(계획의 R-B01~04 / R-B05~08 구분은 기준정보 확인 전까지 반영하지 않음).
 */
public final class Dispatcher {

    public enum AssignmentReason { NEAREST, REASSIGN_CELL_FAULT, REASSIGN_AGV_LOST, REASSIGN_AGV_STALLED, MANUAL }

    /**
     * @param nodePath      AGV 현재 노드 → 출발지 → 도착지 전체 경로(order 의 노드 목록 근거)
     * @param pickupDistanceM AGV 현재 위치에서 출발지까지 거리(ETA 계산 근거)
     * @param cellId        leg 1 이면 선택된 셀, leg 2 는 null
     * @param offsetsM      nodePath 의 각 노드까지 누적 거리(m). 남은 시간 계산(RemainingTime)에 쓴다
     * @param pickupIndex   nodePath 에서 출발지 노드의 위치
     */
    public record Assignment(Task task, String agvId, AssignmentReason reason, List<String> nodePath,
                             double pickupDistanceM, String cellId, double dropDistanceM,
                             List<Double> offsetsM, int pickupIndex) {}

    public static final String NO_IDLE_AGV = "NO_IDLE_AGV";
    public static final String NO_ROUTE = "NO_ROUTE";
    public static final String UNKNOWN_NODE = "UNKNOWN_NODE";
    public static final String NO_CELL = "NO_CELL";
    public static final String UNKNOWN_SPEC = "UNKNOWN_SPEC";
    public static final String NO_SOURCE = "NO_SOURCE";
    /** 한 task 를 처리하다 예외가 났다. 그 task 만 대기로 남기고 나머지는 계속 배정한다. */
    public static final String INTERNAL_ERROR = "INTERNAL_ERROR";
    /** 잡아 둔 AGV(T3-ZZZ 선행 대기)가 아직 받을 수 없다(가는 중). NO_IDLE_AGV 와 달리 복귀 중 AGV 를 멈추지 않는다. */
    public static final String RESERVED_AGV_NOT_READY = "RESERVED_AGV_NOT_READY";

    public record Waiting(String taskId, String reason) {}

    public record Round(List<Assignment> assignments, List<Waiting> waiting) {}

    private final MasterData md;
    private final RouteFinder routes;
    private final CellSelector cells;
    /** 새 task 를 맡길 수 없는 AGV(충전 중·충전 필요 등). 기본은 아무도 빼지 않는다. */
    private java.util.function.Predicate<String> excluded = id -> false;

    /** 이 조건이 true 인 AGV 는 배차 후보에서 뺀다(예: 충전 관리, T3-44). */
    public void excludeWhen(java.util.function.Predicate<String> excluded) {
        this.excluded = excluded == null ? id -> false : excluded;
    }

    /** (task_id, 이전 AGV) 가 진행 없음 판정으로 취소한 쌍인가(T3-77). 기본은 아무것도 아니다. */
    private java.util.function.BiPredicate<String, String> stalled = (taskId, agvId) -> false;

    /** 이 조건이 true 인 재배정은 REASSIGN_AGV_STALLED, 아니면 지금처럼 REASSIGN_AGV_LOST 로 알린다. */
    public void stalledWhen(java.util.function.BiPredicate<String, String> stalled) {
        this.stalled = stalled == null ? (taskId, agvId) -> false : stalled;
    }

    /** task_id → 그 task 를 잡아 둔 AGV(없으면 null). 기본은 아무것도 잡지 않는다(T3-ZZZ). */
    private Function<String, String> reservedFor = taskId -> null;

    /**
     * task 를 한 AGV 몫으로 잡아 둔다(T3-ZZZ: 도킹으로 가는 선행 대기 AGV 가 그 셀의 leg 2 를 맡게). 가장 가까운 AGV 를 고르는
     * 규칙은 그대로이고, 잡아 둔 task 의 후보를 그 AGV 하나로 줄이고 그 AGV 를 다른 task 에 주지 않을 뿐이다.
     * 잡아 둔 AGV 를 모르거나, 통신이 정상이 아니거나, 격리 중이면 잡지 않은 것으로 보고 기존 규칙대로 고른다.
     */
    public void reservedFor(Function<String, String> reservedFor) {
        this.reservedFor = reservedFor == null ? taskId -> null : reservedFor;
    }

    public Dispatcher(MasterData md, RouteFinder routes, CellSelector cells) {
        this.md = md;
        this.routes = routes;
        this.cells = cells;
    }

    /**
     * 한 번의 배차 라운드. 준비된 task 를 대기열 순서로 하나씩 배정하고 board 를 갱신한다(assign 호출).
     *
     * @param cellStatus 설비 상태(고장/사용 중). 모르는 셀은 정상·비어 있음으로 본다(가정 A-CELL)
     */
    public Round dispatch(TaskBoard board, FleetRegistry fleet, Function<String, CellStatus> cellStatus) {
        List<Assignment> assignments = new ArrayList<>();
        List<Waiting> waiting = new ArrayList<>();
        Set<String> busy = new HashSet<>(board.busyAgvs());
        Set<String> reserved = new HashSet<>(board.reservedCells());

        List<Task> queue = new ArrayList<>(board.reassignableTasks()); // 끊긴 AGV 의 task 를 먼저
        queue.addAll(board.readyTasks());
        // 잡아 둔 task ↔ AGV(T3-ZZZ). 쓸 수 있는 AGV 만 잡는다: 못 쓰게 되면 기존 규칙대로
        Map<String, String> heldAgvOfTask = new HashMap<>();
        Map<String, String> heldTaskOfAgv = new HashMap<>();
        for (Task t : queue) {
            String agv = reservedOrNull(t.taskId());
            if (agv != null && usableForReservation(agv, fleet) && !heldTaskOfAgv.containsKey(agv)) {
                heldAgvOfTask.put(t.taskId(), agv);
                heldTaskOfAgv.put(agv, t.taskId());
            }
        }
        for (Task t : queue) {
            try {
                // 키트 공급은 부품 AGV 만, 차체 운반은 차체 AGV 만 맡는다(섞지 않는다)
                AgvType wantedAgv = t.type() == TaskType.KIT_SUPPLY ? AgvType.PARTS : AgvType.BODY;
                String source = t.source();
                if (source == null) {
                    waiting.add(new Waiting(t.taskId(), NO_SOURCE));
                    continue;
                }
                String destination = t.destination();
                boolean lostReassign = t.status() == TaskStatus.BLOCKED;
                AssignmentReason reason = !lostReassign ? AssignmentReason.NEAREST
                        : stalled.test(t.taskId(), t.agvId()) ? AssignmentReason.REASSIGN_AGV_STALLED // 진행 없음 취소 기록이 있을 때만
                        : AssignmentReason.REASSIGN_AGV_LOST;
                String chosenCell = null;
                if (t.leg() == 1 && destination == null && !lostReassign) {
                    SpecRule rule = md.specs().get(t.spec());
                    if (rule == null) {
                        waiting.add(new Waiting(t.taskId(), UNKNOWN_SPEC));
                        continue;
                    }
                    Set<String> taken = reserved;
                    Optional<CellChoice> choice = cells.choose(rule, id -> {
                        CellStatus s = cellStatus.apply(id);
                        return new CellStatus(id, s.faulted(), s.occupied() || taken.contains(id));
                    });
                    if (choice.isEmpty()) {
                        waiting.add(new Waiting(t.taskId(), NO_CELL));
                        continue;
                    }
                    chosenCell = choice.get().cellId();
                    destination = chosenCell;
                    if (choice.get().reason() == Reason.OVERFLOW_FAULT) {
                        reason = AssignmentReason.REASSIGN_CELL_FAULT;
                    }
                }
                Optional<String> srcNode = md.nodeOfStation(source);
                Optional<String> dstNode = md.nodeOfStation(destination);
                if (srcNode.isEmpty() || dstNode.isEmpty()) {
                    waiting.add(new Waiting(t.taskId(), UNKNOWN_NODE));
                    continue;
                }

                String best = null;
                Route bestToPickup = null;
                AgvProfile bestProfile = null;
                boolean sawIdle = false;
                boolean sawUnknownNode = false;
                String held = heldAgvOfTask.get(t.taskId()); // 잡아 둔 task 면 그 AGV 만 본다
                for (AgvProfile profile : md.agvs().values()) {
                    if (profile.type() != wantedAgv || busy.contains(profile.agvId())
                            || fleet.isQuarantined(profile.agvId()) || excluded.test(profile.agvId())) {
                        continue;
                    }
                    String heldFor = heldTaskOfAgv.get(profile.agvId());
                    if ((held != null && !held.equals(profile.agvId()))
                            || (heldFor != null && !heldFor.equals(t.taskId()))) {
                        continue; // 다른 AGV 몫으로 잡힌 task, 또는 다른 task 몫으로 잡힌 AGV
                    }
                    Optional<AgvSnapshot> snap = fleet.snapshot(profile.agvId());
                    if (snap.isEmpty() || !snap.get().idle()) {
                        continue;
                    }
                    sawIdle = true;
                    try {
                        Route toPickup = routes.find(snap.get().lastNodeId(), srcNode.get(), profile.network());
                        if (best == null || toPickup.lengthM() < bestToPickup.lengthM() - 1e-9
                                || (Math.abs(toPickup.lengthM() - bestToPickup.lengthM()) <= 1e-9
                                        && profile.agvId().compareTo(best) < 0)) {
                            best = profile.agvId();
                            bestToPickup = toPickup;
                            bestProfile = profile;
                        }
                    } catch (RouteException.UnknownNode e) {
                        sawUnknownNode = true;
                    } catch (RouteException.NoRoute e) {
                        // 이 AGV 로는 갈 수 없음 — 다른 후보를 본다
                    }
                }
                if (best == null) {
                    waiting.add(new Waiting(t.taskId(), held != null ? RESERVED_AGV_NOT_READY
                            : !sawIdle ? NO_IDLE_AGV : sawUnknownNode ? UNKNOWN_NODE : NO_ROUTE));
                    continue;
                }
                Route toDrop;
                try {
                    toDrop = routes.find(srcNode.get(), dstNode.get(), bestProfile.network());
                } catch (RouteException.UnknownNode e) {
                    waiting.add(new Waiting(t.taskId(), UNKNOWN_NODE));
                    continue;
                } catch (RouteException.NoRoute e) {
                    waiting.add(new Waiting(t.taskId(), NO_ROUTE));
                    continue;
                }
                List<String> path = new ArrayList<>(bestToPickup.nodePath());
                path.addAll(toDrop.nodePath().subList(1, toDrop.nodePath().size())); // 출발지 노드는 한 번만
                board.assign(t.taskId(), best, chosenCell);
                busy.add(best);
                if (chosenCell != null) {
                    reserved.add(chosenCell);
                }
                List<Double> offsets = new ArrayList<>(bestToPickup.offsetsM());
                for (double d : toDrop.offsetsM().subList(1, toDrop.offsetsM().size())) {
                    offsets.add(bestToPickup.lengthM() + d);
                }
                assignments.add(new Assignment(t, best, reason, path, bestToPickup.lengthM(), chosenCell,
                        toDrop.lengthM(), offsets, bestToPickup.nodePath().size() - 1));
            } catch (RuntimeException e) { // 이 task 만 대기로 남기고 다음 task 로 간다
                waiting.add(new Waiting(t.taskId(), INTERNAL_ERROR));
            }
        }
        return new Round(assignments, waiting);
    }

    private String reservedOrNull(String taskId) {
        try {
            return reservedFor.apply(taskId);
        } catch (RuntimeException e) {
            return null; // 잡아 두기를 판단하지 못하면 잡지 않는다(기존 규칙)
        }
    }

    /** 잡아 둘 수 있는 AGV: 기준정보에 있고, 격리 중이 아니고, 통신이 정상. (가는 중·PARK order 열림은 잡아 둔다) */
    private boolean usableForReservation(String agvId, FleetRegistry fleet) {
        return md.agvs().containsKey(agvId) && !fleet.isQuarantined(agvId)
                && fleet.snapshot(agvId).map(s -> s.link() == FleetRegistry.Link.ONLINE).orElse(false);
    }

    /**
     * 관제 요원이 고른 AGV 로 이미 목적지가 정해진 task 를 옮길 때의 배정안(MANUAL). board 는 바꾸지 않는다.
     * 새 AGV 가 이 task 를 맡을 종류이고, 통신 정상으로 쉬며, 진행 중인 task 가 없고, 후보 제외(돌아온 AGV)가 아니며,
     * 현재 위치에서 출발지·도착지까지 경로가 있을 때만 값이 있다.
     */
    public Optional<Assignment> planManual(TaskBoard board, FleetRegistry fleet, Task t, String agvId) {
        AgvProfile profile = md.agvs().get(agvId);
        AgvType wantedAgv = t.type() == TaskType.KIT_SUPPLY ? AgvType.PARTS : AgvType.BODY;
        if (profile == null || profile.type() != wantedAgv || board.busyAgvs().contains(agvId)
                || fleet.isQuarantined(agvId) || excluded.test(agvId) || t.source() == null
                || t.destination() == null) {
            return Optional.empty();
        }
        Optional<AgvSnapshot> snap = fleet.snapshot(agvId);
        Optional<String> srcNode = md.nodeOfStation(t.source());
        Optional<String> dstNode = md.nodeOfStation(t.destination());
        if (snap.isEmpty() || !snap.get().idle() || srcNode.isEmpty() || dstNode.isEmpty()) {
            return Optional.empty();
        }
        try {
            Route toPickup = routes.find(snap.get().lastNodeId(), srcNode.get(), profile.network());
            Route toDrop = routes.find(srcNode.get(), dstNode.get(), profile.network());
            List<String> path = new ArrayList<>(toPickup.nodePath());
            path.addAll(toDrop.nodePath().subList(1, toDrop.nodePath().size()));
            List<Double> offsets = new ArrayList<>(toPickup.offsetsM());
            for (double d : toDrop.offsetsM().subList(1, toDrop.offsetsM().size())) {
                offsets.add(toPickup.lengthM() + d);
            }
            return Optional.of(new Assignment(t, agvId, AssignmentReason.MANUAL, path, toPickup.lengthM(), null,
                    toDrop.lengthM(), offsets, toPickup.nodePath().size() - 1));
        } catch (RouteException e) {
            return Optional.empty();
        }
    }

    /**
     * 셀 고장으로 같은 AGV 의 도착지를 바꾼 새 경로(REASSIGN_CELL_FAULT). board 는 바꾸지 않는다.
     *
     * @param currentNode AGV 의 현재 노드(취소가 끝난 뒤의 위치)
     * @param viaPickup   true 면 현재 노드 → 출발지 → 새 도착지(싣기 전), false 면 현재 노드 → 새 도착지(싣고 가는 중)
     */
    public Optional<Assignment> planRedirect(Task t, String agvId, String currentNode, String newDestination,
            boolean viaPickup) {
        AgvProfile profile = md.agvs().get(agvId);
        Optional<String> dstNode = md.nodeOfStation(newDestination);
        Optional<String> srcNode = t.source() == null ? Optional.empty() : md.nodeOfStation(t.source());
        if (profile == null || currentNode == null || dstNode.isEmpty() || (viaPickup && srcNode.isEmpty())) {
            return Optional.empty();
        }
        try {
            if (!viaPickup) {
                Route r = routes.find(currentNode, dstNode.get(), profile.network());
                return Optional.of(new Assignment(t, agvId, AssignmentReason.REASSIGN_CELL_FAULT, r.nodePath(), 0.0,
                        newDestination, r.lengthM(), r.offsetsM(), 0));
            }
            Route toPickup = routes.find(currentNode, srcNode.get(), profile.network());
            Route toDrop = routes.find(srcNode.get(), dstNode.get(), profile.network());
            List<String> path = new ArrayList<>(toPickup.nodePath());
            path.addAll(toDrop.nodePath().subList(1, toDrop.nodePath().size()));
            List<Double> offsets = new ArrayList<>(toPickup.offsetsM());
            for (double d : toDrop.offsetsM().subList(1, toDrop.offsetsM().size())) {
                offsets.add(toPickup.lengthM() + d);
            }
            return Optional.of(new Assignment(t, agvId, AssignmentReason.REASSIGN_CELL_FAULT, path, toPickup.lengthM(),
                    newDestination, toDrop.lengthM(), offsets, toPickup.nodePath().size() - 1));
        } catch (RouteException e) {
            return Optional.empty();
        }
    }
}
