package com.sfaas3.team3.fms.mqtt;

import com.sfaas3.team3.fms.cell.domain.CellSelector.CellStatus;
import com.sfaas3.team3.fms.command.domain.InstantActionTracker;
import com.sfaas3.team3.fms.charge.domain.ChargeManager;
import com.sfaas3.team3.fms.charge.domain.ChargeRouting;
import com.sfaas3.team3.fms.charge.domain.ChargeState;
import com.sfaas3.team3.fms.command.domain.InstantActionTracker.ActionType;
import com.sfaas3.team3.fms.command.domain.InstantActionTracker.Command;
import com.sfaas3.team3.fms.command.domain.InstantActionTracker.Status;
import com.sfaas3.team3.fms.dispatch.domain.Dispatcher;
import com.sfaas3.team3.fms.dispatch.domain.Dispatcher.Assignment;
import com.sfaas3.team3.fms.dispatch.domain.Dispatcher.Round;
import com.sfaas3.team3.fms.dispatch.domain.RemainingTime;
import com.sfaas3.team3.fms.fleet.domain.FleetRegistry;
import com.sfaas3.team3.fms.fleet.domain.FleetRegistry.AgvReport;
import com.sfaas3.team3.fms.fleet.domain.FleetRegistry.ConnectionState;
import com.sfaas3.team3.fms.fleet.domain.FleetRegistry.Link;
import com.sfaas3.team3.fms.fleet.domain.FleetRegistry.LinkChange;
import com.sfaas3.team3.fms.kit.domain.KitInventory;
import com.sfaas3.team3.fms.masterdata.domain.MasterData.KitPolicy;
import com.sfaas3.team3.fms.task.domain.AgvProgress;
import com.sfaas3.team3.fms.task.domain.Plan;
import com.sfaas3.team3.fms.task.domain.Task;
import com.sfaas3.team3.fms.task.domain.TaskBoard;
import com.sfaas3.team3.fms.task.domain.TaskStatus;
import com.sfaas3.team3.fms.traffic.domain.TrafficManager;
import com.sfaas3.team3.fms.traffic.domain.TrafficManager.Grant;
import com.sfaas3.team3.fms.traffic.domain.TrafficManager.WaitReason;
import com.sfaas3.team3.fms.traffic.domain.TrafficManager.Waiting;
import com.sfaas3.team3.fms.mqtt.EquipEventParser.KitEvent;
import com.sfaas3.team3.fms.mqtt.StatusParsers.EquipStatus;
import com.sfaas3.team3.fms.mqtt.StatusParsers.LineStatus;
import com.sfaas3.team3.fms.mqtt.VehicleEventParser.BodyRegistered;
import com.sfaas3.team3.fms.mqtt.VehicleEventParser.Step;
import com.sfaas3.team3.fms.mqtt.VehicleEventParser.VehicleEvent;
import java.time.Duration;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * 구독 → 도메인 호출 → 발행(T3-10 §3 `mqtt`). 버스 인터페이스 뒤에 있어 브로커 없이 테스트된다.
 * 모든 진입점은 같은 모니터로 직렬화한다(도메인 객체는 단일 writer 가정).
 *
 * <p>구독: plan/released, vehicle/event(BODY_REGISTERED·STEP), equip/+/status, line/BF/status, AGV state·connection.
 * 발행: AGV order, `fms/task`, `fms/assignment`. `msg_id` 가 같은 메시지는 두 번째부터 무시한다(계약 §1).
 * 셀 상태는 받은 설비 상태에서 만든다(설비 ID 앞 구역이 셀: `S2-EQ1`→`S2`, 하나라도 FAULT 면 고장, 차 번호가
 * 있는 설비가 있으면 사용 중). 그 셀의 설비 상태를 아직 못 받았으면 생성자의 대체 함수로 본다(가정 A-CELL).
 */
public final class FmsMqttHandler {
    public static final String AGV_LOST = "AGV_LOST";
    /** 키팅대(키트 공급의 출발지). 기준정보 스테이션 ID. */
    static final String KITTING_STATION = "ST-KT";

    private final MessageBus bus;
    private final TaskBoard board;
    private final FleetRegistry fleet;
    private final Dispatcher dispatcher;
    private final VdaOrderBuilder orders;
    private final FmsMessages messages;
    private final Function<String, CellStatus> cellStatus;
    private static final int SEEN_LIMIT = 10_000;
    private final Set<String> seenMsgIds = new LinkedHashSet<>();
    private final Map<String, EquipStatus> equips = new HashMap<>();
    private final KitInventory kitInventory = new KitInventory();
    private final BiFunction<String, String, Optional<KitPolicy>> kitPolicy;
    private LineStatus bfStatus;
    /** task 별 남은 시간 계산 도구(배정 때 만들고, 끝나면 지운다). */
    private final Map<String, RemainingTime> remainingByTask = new HashMap<>();
    /** task 별로 마지막에 내보낸 eta_s. */
    private final Map<String, Integer> lastEta = new HashMap<>();
    private final Map<String, String> lastNodeByAgv = new HashMap<>();
    /** 상태가 안 바뀌어도 eta_s 가 이만큼(초) 이상 달라지면 fms/task 를 다시 내보낸다. */
    static final int ETA_REPUBLISH_STEP_S = 5;
    /**
     * 통신이 끊긴 사이 task 를 다른 AGV 에 넘긴 AGV(T3-27, §3.9 4-1). 돌아오면 다른 order 보다 먼저 cancelOrder 를 보내고,
     * 그 actionId 의 FINISHED + 남은 경로 없음 + 적재 없음이 확인될 때까지 배차 후보에서 뺀다.
     */
    private static final class StaleOrder {
        final String orderId;
        String cancelActionId; // 보낸 뒤에만 값이 있다. 한 번만 보낸다(재전송 규칙은 아직 없다)

        StaleOrder(String orderId) {
            this.orderId = orderId;
        }
    }

    private final Map<String, StaleOrder> staleAgvs = new HashMap<>();

    // ---- 점유(T3-42): 기본은 꺼짐(NONE). 켜면 order 는 base/horizon + HARD 액션으로 나간다 ----
    /** 점유 때문에 기다리는 task 의 block_cause(§3.7 제안 값). 값이 바뀌면 {@link #trafficCause}만 고친다. */
    public static final String INTERSECTION_OCCUPIED = "INTERSECTION_OCCUPIED";
    public static final String EDGE_OCCUPIED = "EDGE_OCCUPIED";
    public static final String ROUTE_BLOCKED = "ROUTE_BLOCKED";
    public static final String DEADLOCK_SUSPECTED = "DEADLOCK_SUSPECTED";

    private TrafficManager traffic = TrafficManager.NONE;

    /** AGV 별로 마지막에 보낸 order: 어느 task 의 어떤 경로·액션을 몇 개 노드까지 확정했는가. */
    private record SentOrder(String taskId, List<String> path, List<VdaOrderBuilder.NodeAction> actions,
            int releasedCount, boolean charge, int updateId) {}

    private final Map<String, SentOrder> sentOrders = new HashMap<>();
    /** 점유 때문에 BLOCKED 로 만든 AGV → 그때의 block_cause. */
    private final Map<String, String> trafficBlocked = new HashMap<>();
    /** 일 없이 남의 길을 막는 AGV 를 보낼 대기 장소 경로(AGV, 지금 노드 → 경로). 없으면 보내지 않는다. */
    private java.util.function.BiFunction<String, String, Optional<List<String>>> parking;
    /** 대기 장소로 가는 중인 AGV → 그 order 의 orderId. */
    private final Map<String, String> parkOrders = new HashMap<>();
    private int parkSeq;
    /** 충전 관리(T3-44). 켜지 않으면 null 이고 기존과 똑같이 동작한다. */
    private ChargeManager charge;
    private ChargeRouting chargeRouting;
    private int chargeSeq;
    /** AGV 별로 지금 가는 중인 충전 order 의 orderId(MOVING 인 동안만). 실패·취소를 한 번만 처리하려고 쓴다. */
    private final Map<String, String> chargeOrderByAgv = new HashMap<>();
    private int duplicates = 0;
    private int malformed = 0;
    private int ignored = 0;

    /** instantActions 응답을 기다리는 기본 시간(가정: 계약에 값이 없어 FMS 가 정함). */
    public static final Duration DEFAULT_ACTION_TIMEOUT = Duration.ofSeconds(10);
    /** 취소 성공 뒤 task 가 막히는 이유(재배정은 T3-27 에서). */
    public static final String ORDER_CANCELLED = "ORDER_CANCELLED";
    public static final String ORDER_CANCELLED_LOADED = "ORDER_CANCELLED_LOADED";
    /** 명령을 보내지 않고 거절하는 이유. */
    public static final String UNKNOWN_AGV = "UNKNOWN_AGV";
    public static final String AGV_OFFLINE = "AGV_OFFLINE";
    public static final String NO_ACTIVE_ORDER = "NO_ACTIVE_ORDER";

    /**
     * @param published true 면 이번 호출로 AGV 에 보냈다. false 이고 rejection 이 null 이면 같은 명령이 이미 진행 중이라
     *                  그 actionId 를 그대로 돌려준 것이다(새로 보내지 않음)
     * @param rejection 보내지 않은 이유(UNKNOWN_AGV, AGV_OFFLINE, NO_ACTIVE_ORDER). 보냈으면 null
     */
    public record Request(String actionId, boolean published, String rejection) {}

    private final InstantActionTracker actions;
    private Consumer<Command> commandListener = c -> { };

    public FmsMqttHandler(MessageBus bus, TaskBoard board, FleetRegistry fleet, Dispatcher dispatcher,
            VdaOrderBuilder orders, FmsMessages messages, Function<String, CellStatus> cellStatus) {
        this(bus, board, fleet, dispatcher, orders, messages, cellStatus, DEFAULT_ACTION_TIMEOUT, null);
    }

    public FmsMqttHandler(MessageBus bus, TaskBoard board, FleetRegistry fleet, Dispatcher dispatcher,
            VdaOrderBuilder orders, FmsMessages messages, Function<String, CellStatus> cellStatus,
            Duration actionTimeout) {
        this(bus, board, fleet, dispatcher, orders, messages, cellStatus, actionTimeout, null);
    }

    /**
     * @param kitPolicy 셀·키트별 재고 기준(재주문점·공급 수량). null 이면 키트 공급 task 를 만들지 않는다
     */
    public FmsMqttHandler(MessageBus bus, TaskBoard board, FleetRegistry fleet, Dispatcher dispatcher,
            VdaOrderBuilder orders, FmsMessages messages, Function<String, CellStatus> cellStatus,
            BiFunction<String, String, Optional<KitPolicy>> kitPolicy) {
        this(bus, board, fleet, dispatcher, orders, messages, cellStatus, DEFAULT_ACTION_TIMEOUT, kitPolicy);
    }

    public FmsMqttHandler(MessageBus bus, TaskBoard board, FleetRegistry fleet, Dispatcher dispatcher,
            VdaOrderBuilder orders, FmsMessages messages, Function<String, CellStatus> cellStatus,
            Duration actionTimeout, BiFunction<String, String, Optional<KitPolicy>> kitPolicy) {
        this.kitPolicy = kitPolicy;
        this.actions = new InstantActionTracker(actionTimeout);
        this.bus = bus;
        this.board = board;
        this.fleet = fleet;
        this.dispatcher = dispatcher;
        this.orders = orders;
        this.messages = messages;
        this.cellStatus = cellStatus;
    }

    /** 점유 관리자를 붙인다(기본은 {@link TrafficManager#NONE} = 아무것도 막지 않음, order 도 지금과 같다). */
    public synchronized void setTraffic(TrafficManager traffic) {
        this.traffic = traffic == null ? TrafficManager.NONE : traffic;
    }

    /** 충전 관리를 켠다. 배터리 낮은 AGV 의 충전 order 를 내고 충전 중에는 배차에서 뺀다(배차 제외는 Dispatcher 에 따로 건다). */
    public synchronized void enableCharge(ChargeManager manager, ChargeRouting routing) {
        this.charge = manager;
        this.chargeRouting = routing;
    }

    /** 점유 때문에 기다리는 AGV 의 앞을 가로막은 쉬는 AGV 를 대기 장소로 보내는 계획을 붙인다(점유를 켠 경우에만 쓰인다). */
    public synchronized void setParking(java.util.function.BiFunction<String, String, Optional<List<String>>> parking) {
        this.parking = parking;
    }

    public void start() {
        bus.subscribe(Topics.PLAN_RELEASED, (t, p) -> onPlan(p));
        bus.subscribe(Topics.VEHICLE_EVENT, (t, p) -> onVehicleEvent(p));
        bus.subscribe(Topics.EQUIP_STATUS_FILTER, (t, p) -> onEquipStatus(p));
        bus.subscribe(Topics.EQUIP_EVENT_FILTER, (t, p) -> onEquipEvent(p));
        bus.subscribe(Topics.LINE_BF_STATUS, (t, p) -> onLineStatus(p));
        bus.subscribe(Topics.AGV_STATE_FILTER, this::onAgvState);
        bus.subscribe(Topics.AGV_CONNECTION_FILTER, this::onAgvConnection);
    }

    /** 마지막으로 받은 BF 라인 상태(없으면 null). */
    public synchronized LineStatus bfStatus() {
        return bfStatus;
    }

    /** `msg_id` 중복으로 버린 메시지 수. */
    public synchronized int duplicates() {
        return duplicates;
    }

    /** 형식 오류로 버린 메시지 수. */
    public synchronized int malformed() {
        return malformed;
    }

    /** 모르는 AGV 등으로 무시한 메시지 수. */
    public synchronized int ignored() {
        return ignored;
    }

    // ------------------------------------------------------------------ 들어오는 것
    public synchronized void onPlan(String payload) {
        Plan plan;
        try {
            plan = PlanParser.parse(payload);
        } catch (RuntimeException e) { // IllegalArgumentException, DateTimeParseException
            malformed++;
            return;
        }
        board.applyPlan(plan);
        publishChanges();
    }

    public synchronized void onAgvState(String topic, String payload) {
        String agvId = Topics.agvIdOf(topic);
        AgvReport report;
        try {
            if (agvId == null) {
                throw new IllegalArgumentException("토픽에서 agv_id 를 못 뽑음: " + topic);
            }
            report = VdaParser.parseState(agvId, payload);
        } catch (IllegalArgumentException e) {
            malformed++;
            return;
        }
        if (!fleet.onReport(report)) {
            ignored++;
            return;
        }
        trafficOnReport(agvId, report, payload);
        applyLinkChanges(); // 복구(LOST→ONLINE)로 task 가 재개된 뒤에 이 보고의 진행을 반영한다
        boolean cancelSucceeded = applyCommandResults(actions.onReport(report, clock()));
        releaseIfCleared(agvId, report);
        reportToCharge(report);
        // 취소가 끝나지 않았거나 방금 성공한 보고는 order 진행(배송 완료 추정)으로 읽지 않는다.
        // 취소가 끝난 AGV 의 state 는 정상 완료와 같은 모양(orderId 유지, 남은 경로 없음)이라 구분할 수 없다.
        if (!cancelSucceeded && actions.openCancel(agvId).isEmpty()) {
            board.onAgvProgress(new AgvProgress(agvId, report.orderId(), report.lastNodeId(), report.driving(),
                    report.orderFinished()));
        }
        lastNodeByAgv.put(agvId, report.lastNodeId()); // ETA 다시 계산용 위치. 취소 중이어도 위치는 맞다
        afterChange();
        refreshEta(agvId);
    }

    public synchronized void onAgvConnection(String topic, String payload) {
        String agvId = Topics.agvIdOf(topic);
        ConnectionState state;
        try {
            if (agvId == null) {
                throw new IllegalArgumentException("토픽에서 agv_id 를 못 뽑음: " + topic);
            }
            state = VdaParser.parseConnection(payload);
        } catch (IllegalArgumentException e) {
            malformed++;
            return;
        }
        if (!fleet.onConnection(agvId, state)) {
            ignored++;
            return;
        }
        tick();
    }

    public synchronized void onVehicleEvent(String payload) {
        VehicleEvent ev;
        try {
            ev = VehicleEventParser.parse(payload);
        } catch (RuntimeException e) {
            malformed++;
            return;
        }
        if (isDuplicate(ev.msgId())) {
            return;
        }
        if (ev instanceof BodyRegistered b) {
            onBodyRegistered(b.planId(), b.planSeq(), b.bodyNo());
        } else if (ev instanceof Step s) {
            onStep(s.bodyNo(), s.stepId(), s.phase(), s.result());
        }
    }

    public synchronized void onEquipStatus(String payload) {
        EquipStatus st;
        try {
            st = StatusParsers.parseEquip(payload);
        } catch (RuntimeException e) {
            malformed++;
            return;
        }
        if (isDuplicate(st.msgId())) {
            return;
        }
        equips.put(st.equipId(), st);
        afterChange(); // 셀이 풀리거나 고장 나면 대기 중인 task 를 다시 본다
    }

    /** `equip/{id}/event`: 키트 이벤트만 쓴다(재고는 이벤트의 stock 그대로). 다른 이벤트는 무시한다. */
    public synchronized void onEquipEvent(String payload) {
        KitEvent ev;
        try {
            ev = EquipEventParser.parse(payload).orElse(null);
        } catch (RuntimeException e) {
            malformed++;
            return;
        }
        if (ev == null || isDuplicate(ev.msgId())) {
            return;
        }
        String zone = zoneOf(ev.equipId());
        boolean changed = kitInventory.update(zone, ev.kitCode(), ev.stock(), ev.ts());
        if (changed && ev.type() == KitEvent.Type.CONSUMED) {
            requestKitSupplyIfLow(zone, ev);
        }
    }

    /** 사용 뒤 재고가 재주문점 이하이면 키트 공급 task 를 만든다(같은 셀·키트에 진행 중인 것이 있으면 만들지 않는다). */
    private void requestKitSupplyIfLow(String zone, KitEvent ev) {
        if (kitPolicy == null) {
            return;
        }
        Optional<KitPolicy> policy = kitPolicy.apply(zone, ev.kitCode());
        if (policy.isEmpty()) {
            ignored++; // 재고 기준에 없는 셀·키트
            return;
        }
        if (ev.stock() <= policy.get().reorderPoint()) {
            board.requestKitSupply(zone, ev.kitCode(), policy.get().supplyQty(), ev.ts(), KITTING_STATION,
                    "ST-" + zone + "-S");
            afterChange();
        }
    }

    /** 키트 이벤트로 알게 된 셀·키트별 재고. */
    public synchronized KitInventory kitInventory() {
        return kitInventory;
    }

    public synchronized void onLineStatus(String payload) {
        LineStatus st;
        try {
            st = StatusParsers.parseLine(payload);
        } catch (RuntimeException e) {
            malformed++;
            return;
        }
        if (isDuplicate(st.msgId())) {
            return;
        }
        if (st.zoneId().equals("BF")) {
            bfStatus = st;
        }
    }

    private boolean isDuplicate(String msgId) {
        if (!seenMsgIds.add(msgId)) {
            duplicates++;
            return true;
        }
        if (seenMsgIds.size() > SEEN_LIMIT) {
            Iterator<String> it = seenMsgIds.iterator();
            it.next();
            it.remove();
        }
        return false;
    }

    /** 받은 설비 상태로 셀 상태를 만든다. 그 셀의 설비를 하나도 못 받았으면 대체 함수. */
    private CellStatus effectiveCell(String cellId) {
        if (cellId == null) {
            return new CellStatus(null, true, false); // 셀이 없다: 쓸 수 없음
        }
        boolean known = false;
        boolean faulted = false;
        boolean occupied = false;
        for (EquipStatus e : equips.values()) {
            if (!cellId.equals(zoneOf(e.equipId()))) {
                continue;
            }
            known = true;
            faulted |= e.faulted();
            occupied |= e.currentBodyNo() != null;
        }
        return known ? new CellStatus(cellId, faulted, occupied) : cellStatus.apply(cellId);
    }

    /** `S2-EQ1` → `S2`. */
    static String zoneOf(String equipId) {
        int i = equipId.indexOf('-');
        return i < 0 ? equipId : equipId.substring(0, i);
    }

    /** `vehicle/event` 의 BODY_REGISTERED 의미. */
    public synchronized void onBodyRegistered(String planId, int planSeq, String vehicleNo) {
        board.registerBody(planId, planSeq, vehicleNo);
        publishChanges();
    }

    /** `vehicle/event` 의 STEP 의미. 출발 조건이 충족되면 곧바로 배차한다. */
    public synchronized void onStep(String vehicleNo, String stepId, String phase, String result) {
        board.onStep(vehicleNo, stepId, phase, result);
        afterChange();
    }

    // ------------------------------------------------------------------ 주기 점검
    /**
     * 통신 끊김 점검 + 배차. 시계가 흐르면 호출한다(어댑터의 스케줄러). 끊긴 AGV 의 task 는 BLOCKED 로 두고
     * (재배정 S06 은 11/17~19 범위), 다시 오면 재개한다.
     */
    public synchronized void tick() {
        applyLinkChanges();
        markReassignable();
        applyCommandResults(actions.expire(clock()));
        trafficTick();
        afterChange();
    }

    // ------------------------------------------------------------------ instantActions (T3-43)
    /** 결과를 받을 곳(끝났거나 진행이 바뀐 명령마다 호출). 기본은 아무것도 하지 않는다. */
    public synchronized void onCommandResult(Consumer<Command> listener) {
        this.commandListener = listener == null ? c -> { } : listener;
    }

    /** 지금까지 보낸 명령(최근 것). */
    public synchronized List<Command> commands() {
        return actions.commands();
    }

    /** 정지(VDA startPause). */
    public synchronized Request requestPause(String agvId) {
        return request(agvId, ActionType.START_PAUSE);
    }

    /** 재개(VDA stopPause). */
    public synchronized Request requestResume(String agvId) {
        return request(agvId, ActionType.STOP_PAUSE);
    }

    /** 진행 중인 order 취소(VDA cancelOrder). 취소 대상은 그 AGV 가 수행 중인 task 의 order. */
    public synchronized Request requestCancel(String agvId) {
        return request(agvId, ActionType.CANCEL_ORDER);
    }

    private Request request(String agvId, ActionType type) {
        Optional<FleetRegistry.AgvSnapshot> snap = agvId == null ? Optional.empty() : fleet.snapshot(agvId);
        if (snap.isEmpty()) {
            return new Request(null, false, UNKNOWN_AGV);
        }
        if (snap.get().link() != Link.ONLINE) {
            return new Request(null, false, AGV_OFFLINE);
        }
        String orderId = null;
        if (type == ActionType.CANCEL_ORDER) {
            Optional<Task> t = board.activeTaskOf(agvId).filter(x -> TaskStatus.RUNNING.contains(x.status()));
            if (t.isEmpty()) {
                return new Request(null, false, NO_ACTIVE_ORDER); // 진행 중인 order 가 없거나 이미 끝났다
            }
            orderId = t.get().taskId();
        }
        Optional<Command> open = actions.open(agvId, type);
        if (open.isPresent()) {
            return new Request(open.get().actionId(), false, null); // 같은 명령이 진행 중: 새로 보내지 않는다
        }
        Command c = actions.issue(agvId, type, orderId, clock());
        bus.publish(Topics.agvInstantActions(agvId), orders.instantAction(agvId, c.actionId(), type.wire()));
        return new Request(c.actionId(), true, null);
    }

    /**
     * 명령 결과를 task 에 반영한다. @return 이번에 취소가 성공했으면 true
     * <p>취소 성공: 그 AGV 의 진행 중 task 를 BLOCKED(ORDER_CANCELLED[_LOADED])로 둔다. 배송 완료로 읽지 않고, 다른 AGV 로
     * 재배정하는 것은 T3-27 에서 한다(적재물이 있으면 자동 재배정 금지 — 이유만 남긴다).
     * 시간 초과·실패: task 는 그대로 둔다(취소 불명 상태로 두고 재배정하지 않는다).
     */
    private boolean applyCommandResults(List<Command> changed) {
        boolean cancelled = false;
        for (Command c : changed) {
            if (c.type() == ActionType.CANCEL_ORDER && c.status() == Status.SUCCEEDED) {
                board.block(c.agvId(), c.loaded() ? ORDER_CANCELLED_LOADED : ORDER_CANCELLED);
                cancelled = true;
            }
            commandListener.accept(c);
        }
        if (cancelled) {
            publishChanges();
        }
        return cancelled;
    }

    private java.time.Instant clock() {
        return messages.clock().instant();
    }

    private void applyLinkChanges() {
        for (LinkChange c : fleet.sweep()) {
            if (c.to() == Link.LOST) {
                if (charge != null) {
                    charge.release(c.agvId()); // 끊긴 AGV 의 충전기 자리를 돌려준다. 돌아오면 배터리로 다시 판정한다
                }
                board.block(c.agvId(), AGV_LOST);
            } else if (c.from() == Link.LOST && c.to() == Link.ONLINE) {
                if (staleAgvs.containsKey(c.agvId())) {
                    sendStaleCancel(c.agvId()); // task 는 이미 다른 AGV 몫이다: 재개하지 않고 취소부터
                } else {
                    board.resume(c.agvId(), AGV_LOST);
                }
            }
        }
    }

    /**
     * 끊긴 지 commLost + 재배정 대기 시간이 지난 AGV 의 task 를 4-1 조건으로 보고, 맞으면 다른 AGV 에 넘길 수 있게 표시한다.
     * 조건: 마지막 state 에서 loads 없음 + 그 order 의 픽업 노드가 nodeStates 에 남음 + driving=true.
     * 그 밖(적재, 도착·정차, 마지막 state 모름)은 BLOCKED(AGV_LOST) 로 둔다. 후보 AGV 가 없어도 BLOCKED 로 기다린다.
     */
    private void markReassignable() {
        for (FleetRegistry.AgvSnapshot s : fleet.snapshots()) {
            if (s.link() != Link.LOST || !fleet.reassignDue(s.agvId())) {
                continue;
            }
            Optional<Task> task = board.lostPickupTaskOf(s.agvId()).filter(t -> !t.reassignable());
            Optional<AgvReport> last = fleet.lastReport(s.agvId());
            if (task.isEmpty() || last.isEmpty()) {
                continue;
            }
            AgvReport r = last.get();
            Optional<String> pickup = board.pickupNodeOf(task.get());
            if (!r.loaded() && r.driving() && task.get().taskId().equals(r.orderId()) && pickup.isPresent()
                    && r.pendingNodes().contains(pickup.get())) {
                board.markReassignable(task.get().taskId());
            }
        }
    }

    private void sendStaleCancel(String agvId) {
        StaleOrder so = staleAgvs.get(agvId);
        if (so == null || so.cancelActionId != null) {
            return;
        }
        Command c = actions.issue(agvId, ActionType.CANCEL_ORDER, so.orderId, clock());
        so.cancelActionId = c.actionId();
        bus.publish(Topics.agvInstantActions(agvId), orders.instantAction(agvId, c.actionId(), ActionType.CANCEL_ORDER.wire()));
    }

    /**
     * 돌아온 AGV 의 취소가 끝났는지 본다. 같은 actionId 의 FINISHED + nodeStates·edgeStates 비움 + loads 없음이면 다시 쉬는
     * AGV 로 돌려놓는다. 응답이 늦어 명령 추적이 TIMED_OUT 이 된 뒤에 와도 받는다(그때까지 후보에서 뺀다).
     * 다른 actionId 의 FINISHED 는 무시한다.
     */
    private void releaseIfCleared(String agvId, AgvReport r) {
        StaleOrder so = staleAgvs.get(agvId);
        if (so == null || so.cancelActionId == null) {
            return;
        }
        boolean finished = r.actions().stream().anyMatch(a -> a.actionId().equals(so.cancelActionId)
                && "cancelOrder".equals(a.actionType()) && "FINISHED".equals(a.status()));
        if (finished && r.routeEmpty() && !r.loaded()) {
            fleet.release(agvId);
            staleAgvs.remove(agvId);
            trafficRelease(agvId, so.orderId); // 취소가 확인됐다: 이제 이 AGV 의 앞길 예약을 놓는다
        }
    }

    // ------------------------------------------------------------------ 나가는 것
    /** AGV state 를 충전 관리에 알린다. task 가 있거나 정리(취소) 중인 AGV 는 "일하는 중"으로 알린다. */
    private void reportToCharge(AgvReport r) {
        if (charge == null) {
            return;
        }
        String chargeOrder = chargeOrderByAgv.get(r.agvId());
        if (chargeOrder != null && charge.state(r.agvId()) == ChargeState.MOVING && chargeOrderFailed(r, chargeOrder)) {
            chargeOrderByAgv.remove(r.agvId()); // 같은 order 의 실패는 한 번만
            trafficRelease(r.agvId(), chargeOrder);
            // 상태를 푼다. 실제로 그 충전기 노드에 서 있으면 자리는 유지하고, 아니면 돌려준다. 이 보고는 판정에 쓰지 않는다
            charge.fail(r.agvId(), chargeRouting.chargerStationAt(r.lastNodeId()).orElse(null));
            return;
        }
        // 오류가 있는 AGV 는 충전 order 도 받지 못한다(배차에서도 빠진다). 오류가 풀려야 다시 낸다
        boolean busy = board.activeTaskOf(r.agvId()).isPresent() || fleet.isQuarantined(r.agvId())
                || r.errorCount() > 0;
        String station = chargeRouting.chargerStationAt(r.lastNodeId()).orElse(null);
        charge.onReport(r.agvId(), r.batteryPct(), busy, station, r.driving());
        if (charge.state(r.agvId()) != ChargeState.MOVING) {
            String finished = chargeOrderByAgv.remove(r.agvId());
            if (finished != null) {
                trafficRelease(r.agvId(), finished); // 충전소에 닿았거나 끝났다: 앞길 예약을 놓는다(서 있는 노드는 남는다)
            }
        }
    }

    /**
     * 충전 order 가 실패·취소됐는가. VdaParser 가 이미 읽는 값만 쓴다.
     * (1) 거절: 아직 이 order 를 받은 것이 아닌데(state.orderId 가 다르다) 오류가 생겼다(errors 가 있다. orderError·
     * orderUpdateError 의 종류는 읽지 않는다).
     * (2) 충전소에 못 닿은 채 끝남: 이 order 를 받았는데(orderId 같음) 남은 경로가 없고 멈췄으며, 서 있는 곳이 이 AGV 에게
     * 잡아 준 충전기 노드가 아니다(cancelOrder 로 끝난 경우 포함).
     * 아직 order 를 받기 전(orderId 가 다르고 오류 없음)이나 도착(충전기 노드에서 멈춤)은 실패가 아니다.
     * 받지 않은 채 아무 반응이 없는 경우는 시간 규칙이 필요해 다루지 않는다.
     */
    private boolean chargeOrderFailed(AgvReport r, String chargeOrderId) {
        if (!chargeOrderId.equals(r.orderId())) {
            return r.errorCount() > 0;
        }
        if (!r.routeEmpty() || r.driving()) {
            return false;
        }
        String held = charge.pool().chargerOf(r.agvId()).map(c -> c.stationId()).orElse(null);
        String at = chargeRouting.chargerStationAt(r.lastNodeId()).orElse(null);
        return held == null || !held.equals(at);
    }

    /** 충전이 필요한 쉬는 AGV 에게 충전소로 가는 order 를 낸다. task·assignment 메시지는 내지 않는다(내부 처리). */
    private void issueChargeOrders() {
        if (charge == null) {
            return;
        }
        for (ChargeManager.ChargeOrder o : charge.decide(chargeRouting)) {
            Optional<List<String>> path = chargeRouting.path(o.agvId(), o.stationId());
            if (path.isEmpty()) {
                charge.release(o.agvId()); // 갈 길이 없다: 자리를 돌려주고 다음 보고에서 다시 본다
                continue;
            }
            String orderId = "CHG-" + o.agvId() + "-" + clock().toEpochMilli() + "-" + (++chargeSeq);
            if (traffic == TrafficManager.NONE) {
                chargeOrderByAgv.put(o.agvId(), orderId);
                bus.publish(Topics.agvOrder(o.agvId()), orders.build(o.agvId(), orderId, path.get()));
                continue;
            }
            Grant g = traffic.request(o.agvId(), orderId, path.get()); // 충전 이동도 점유의 허가·갱신·해제를 거친다
            if (g.grantedCount() < 1) {
                traffic.release(o.agvId());
                charge.release(o.agvId()); // 지금은 나갈 수 없다: 자리를 돌려주고 다음 보고에서 다시 본다
                continue;
            }
            chargeOrderByAgv.put(o.agvId(), orderId);
            bus.publish(Topics.agvOrder(o.agvId()), orders.build(o.agvId(), orderId, path.get(), 0, g.grantedCount(),
                    List.of()));
            sentOrders.put(o.agvId(), new SentOrder(orderId, List.copyOf(path.get()), List.of(), g.grantedCount(), true, 0));
        }
    }

    private void afterChange() {
        issueChargeOrders();
        Round round = dispatcher.dispatch(board, fleet, this::effectiveCell);
        for (Assignment a : round.assignments()) {
            if (a.reason() == Dispatcher.AssignmentReason.REASSIGN_AGV_LOST && a.task().prevAgvId() != null) {
                staleAgvs.putIfAbsent(a.task().prevAgvId(), new StaleOrder(a.task().taskId()));
                fleet.quarantine(a.task().prevAgvId()); // 돌아와도 취소가 끝날 때까지 후보가 아니다
                // 점유 예약은 놓지 않는다: 끊긴 AGV 가 간선 어디에 있는지 모른다(취소가 확인될 때까지 releaseIfCleared 에서 놓는다)
            }
            publishOrder(a);
            RemainingTime rt = messages.remaining(a);
            remainingByTask.put(a.task().taskId(), rt);
            lastEta.put(a.task().taskId(), rt.atAssignment());
            bus.publish(Topics.FMS_ASSIGNMENT, messages.assignment(a));
        }
        syncTrafficWaits();
        evictIdleBlockers();
        publishChanges();
    }

    private void publishChanges() {
        for (Task t : board.drainChanged()) {
            boolean done = t.status() == TaskStatus.COMPLETED || t.status() == TaskStatus.FAILED
                    || t.status() == TaskStatus.CANCELLED;
            if (done || (t.status() == TaskStatus.BLOCKED && t.blockCause() != null
                    && t.blockCause().startsWith(ORDER_CANCELLED))) {
                trafficRelease(t.agvId(), t.taskId());
            }
            Integer eta;
            if (done) {
                boolean known = remainingByTask.remove(t.taskId()) != null;
                lastEta.remove(t.taskId());
                eta = known ? Integer.valueOf(0) : null;
            } else {
                eta = currentEta(t);
                if (eta != null) {
                    lastEta.put(t.taskId(), eta);
                }
            }
            bus.publish(Topics.FMS_TASK, messages.task(t, eta));
        }
    }

    /** 지금 상태·AGV 위치로 본 남은 시간. 계산할 수 없으면(막힘 등) 마지막에 낸 값을 그대로 쓴다. */
    private Integer currentEta(Task t) {
        RemainingTime rt = remainingByTask.get(t.taskId());
        if (rt == null) {
            return lastEta.get(t.taskId());
        }
        var eta = rt.at(t.status(), lastNodeByAgv.get(t.agvId()));
        return eta.isPresent() ? Integer.valueOf(eta.getAsInt()) : lastEta.get(t.taskId());
    }

    /** AGV 가 움직여 남은 시간이 많이 달라졌으면 같은 task 를 다시 내보낸다(상태 변화가 없을 때). */
    private void refreshEta(String agvId) {
        board.activeTaskOf(agvId).ifPresent(t -> {
            Integer eta = currentEta(t);
            Integer last = lastEta.get(t.taskId());
            if (eta != null && (last == null || Math.abs(eta - last) >= ETA_REPUBLISH_STEP_S)) {
                board.markEtaChanged(t.taskId()); // revision 을 올려야 OnTrack 이 반영한다
                publishChanges();
            }
        });
    }

    // ------------------------------------------------------------------ 점유(T3-42)
    private static final java.util.regex.Pattern LAST_SEQ =
            java.util.regex.Pattern.compile("\"lastNodeSequenceId\"\\s*:\\s*(\\d{1,9})\\b");

    private void trafficOnReport(String agvId, AgvReport report, String payload) {
        if (traffic != TrafficManager.NONE && report.lastNodeId() != null) {
            java.util.regex.Matcher m = LAST_SEQ.matcher(payload == null ? "" : payload);
            Integer seq = m.find() ? Integer.valueOf(m.group(1)) : null;
            String parkId = parkOrders.get(agvId);
            if (parkId != null && parkId.equals(report.orderId()) && report.routeEmpty() && !report.driving()) {
                parkOrders.remove(agvId); // 대기 장소에 닿았다: 앞길 예약을 놓는다(서 있는 노드는 남는다)
                trafficRelease(agvId, parkId);
            }
            applyGrants(traffic.onReport(agvId, report.lastNodeId(), report.orderId(), seq));
        }
    }

    /**
     * 점유 때문에 기다리는 AGV 를 막고 있는 AGV 가 일도 충전도 없이 서 있으면 대기 장소로 보낸다. 쉬는 AGV 가 목적지인 막다른 곳에
     * 서 있으면 기다리는 AGV 는 영영 못 가고, 쉬는 AGV 는 새 일을 받기 전에는 비켜 주지 않기 때문이다(결합 시험에서 확인).
     */
    private void evictIdleBlockers() {
        if (traffic == TrafficManager.NONE || parking == null) {
            return;
        }
        parkOrders.keySet().removeIf(a -> board.activeTaskOf(a).isPresent());
        for (Waiting w : traffic.reportableWaiting()) {
            for (String b : w.blockedBy()) {
                String at = lastNodeByAgv.get(b);
                boolean idle = at != null && !parkOrders.containsKey(b) && board.activeTaskOf(b).isEmpty()
                        && !staleAgvs.containsKey(b) && !chargeOrderByAgv.containsKey(b)
                        && (charge == null || charge.state(b) == ChargeState.NONE)
                        && fleet.snapshot(b).map(s -> s.idle()).orElse(false);
                if (!idle) {
                    continue;
                }
                Optional<List<String>> path = parking.apply(b, at);
                if (path.isEmpty() || path.get().size() < 2) {
                    continue;
                }
                String orderId = "PARK-" + b + "-" + clock().toEpochMilli() + "-" + (++parkSeq);
                Grant g = traffic.request(b, orderId, path.get());
                if (g.grantedCount() < 2) {
                    traffic.release(b);
                    continue;
                }
                parkOrders.put(b, orderId);
                bus.publish(Topics.agvOrder(b), orders.build(b, orderId, path.get(), 0, g.grantedCount(), List.of()));
                sentOrders.put(b, new SentOrder(orderId, List.copyOf(path.get()), List.of(), g.grantedCount(), true, 0));
            }
        }
    }

    private void trafficTick() {
        if (traffic != TrafficManager.NONE) {
            applyGrants(traffic.tick());
        }
    }

    /**
     * 배정한 order 를 내보낸다. 점유를 안 켰으면 지금까지와 같은 order(전 구간 확정, 액션 없음). 켰으면 허가된 앞부분만
     * 확정하고 나머지는 horizon 으로, HARD pick/drop 액션을 함께 담는다. 허가가 0 이면 보내지 않고 task 를 막는다.
     */
    private void publishOrder(Assignment a) {
        Task t = a.task();
        if (traffic == TrafficManager.NONE) {
            bus.publish(Topics.agvOrder(a.agvId()), orders.build(a.agvId(), t.taskId(), a.nodePath(), t.orderUpdateId()));
            return;
        }
        Grant g = traffic.request(a.agvId(), t.taskId(), a.nodePath());
        if (g.grantedCount() < 1) {
            board.block(a.agvId(), ROUTE_BLOCKED); // 위치를 믿을 수 없다: order 를 보내지 않는다(사람이 확인)
            return;
        }
        List<VdaOrderBuilder.NodeAction> acts = OrderActions.forTask(t.type(), t.taskId(), t.vehicleNo(),
                a.nodePath().size(), a.pickupIndex());
        bus.publish(Topics.agvOrder(a.agvId()), orders.build(a.agvId(), t.taskId(), a.nodePath(), t.orderUpdateId(),
                g.grantedCount(), acts));
        sentOrders.put(a.agvId(), new SentOrder(t.taskId(), List.copyOf(a.nodePath()), acts, g.grantedCount(), false,
                t.orderUpdateId()));
    }

    /** 더 확정해도 되는 AGV 에 앵커부터의 suffix 갱신 order 를 보낸다(같은 orderId, 더 높은 orderUpdateId). */
    private void applyGrants(List<Grant> grants) {
        for (Grant gr : grants) {
            SentOrder s = sentOrders.get(gr.agvId());
            if (s == null || !s.taskId().equals(gr.orderKey()) || gr.grantedCount() <= s.releasedCount()) {
                continue;
            }
            int updateId;
            if (s.charge()) { // 충전 order: task 가 없으므로 이 order 만의 번호를 올린다
                updateId = s.updateId() + 1;
            } else {
                // task 가 다른 AGV 로 넘어갔다면(끊긴 AGV 의 옛 예약) 그 AGV 에는 더 보내지 않는다
                if (board.task(s.taskId()).filter(t -> gr.agvId().equals(t.agvId())).isEmpty()) {
                    continue;
                }
                updateId = board.nextOrderUpdateId(s.taskId());
            }
            bus.publish(Topics.agvOrder(gr.agvId()), orders.update(gr.agvId(), s.taskId(), s.path(), updateId,
                    s.releasedCount() - 1, gr.grantedCount(), s.actions()));
            sentOrders.put(gr.agvId(), new SentOrder(s.taskId(), s.path(), s.actions(), gr.grantedCount(), s.charge(),
                    updateId));
        }
    }

    /**
     * task 가 끝났거나 취소되어 AGV 의 앞길 점유를 놓는다(서 있는 노드의 점유는 남는다). 그 AGV 가 이미 다른 task 의
     * order 를 받았으면(같은 라운드에 새로 배정) 새 점유를 지우지 않도록 task 가 같을 때만 놓는다.
     */
    private void trafficRelease(String agvId, String taskId) {
        if (traffic == TrafficManager.NONE || agvId == null) {
            return;
        }
        SentOrder s = sentOrders.get(agvId);
        if (s == null || !s.taskId().equals(taskId)) {
            return;
        }
        sentOrders.remove(agvId);
        applyGrants(traffic.release(agvId));
    }

    /** 임계 시간 이상 기다리는 AGV 의 task 는 BLOCKED + block_cause 로 알리고, 풀리면 원래 단계로 되돌린다. */
    private void syncTrafficWaits() {
        if (traffic == TrafficManager.NONE) {
            return;
        }
        Map<String, Waiting> now = new LinkedHashMap<>();
        for (Waiting w : traffic.reportableWaiting()) {
            now.put(w.agvId(), w);
        }
        for (Waiting w : now.values()) {
            String cause = trafficCause(w.reason());
            String had = trafficBlocked.get(w.agvId());
            if (cause.equals(had)) {
                continue;
            }
            if (had != null) {
                board.resume(w.agvId(), had);
                trafficBlocked.remove(w.agvId());
            }
            boolean running = board.activeTaskOf(w.agvId())
                    .filter(x -> TaskStatus.RUNNING.contains(x.status()) && x.taskId().equals(w.orderKey())).isPresent();
            if (running) {
                board.block(w.agvId(), cause);
                trafficBlocked.put(w.agvId(), cause);
            }
        }
        Iterator<Map.Entry<String, String>> it = trafficBlocked.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, String> e = it.next();
            if (!now.containsKey(e.getKey())) {
                board.resume(e.getKey(), e.getValue());
                it.remove();
            }
        }
    }

    /** 점유 대기 이유 → fms/task 의 block_cause(§3.7 제안 값, 팀 피드백으로 바뀔 수 있어 한 곳에 둔다). */
    static String trafficCause(WaitReason reason) {
        return switch (reason) {
            case ZONE_HELD, NODE_HELD -> INTERSECTION_OCCUPIED;
            case CORRIDOR_OPPOSITE -> EDGE_OCCUPIED;
            case UNKNOWN_ROUTE, POSITION_MISMATCH -> ROUTE_BLOCKED;
            case DEADLOCK_SUSPECTED -> DEADLOCK_SUSPECTED;
        };
    }
}
