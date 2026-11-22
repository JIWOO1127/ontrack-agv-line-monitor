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
import com.sfaas3.team3.fms.masterdata.domain.MasterData.AgvType;
import com.sfaas3.team3.fms.masterdata.domain.MasterData.KitPolicy;
import com.sfaas3.team3.fms.park.domain.ParkPolicy;
import com.sfaas3.team3.fms.park.domain.PreStagePolicy;
import com.sfaas3.team3.fms.park.domain.PreStagePolicy.Candidate;
import com.sfaas3.team3.fms.park.domain.PreStagePolicy.Released;
import com.sfaas3.team3.fms.park.domain.PreStagePolicy.Send;
import com.sfaas3.team3.fms.park.domain.PreStageRoutes;
import com.sfaas3.team3.fms.route.domain.Route;
import com.sfaas3.team3.fms.common.JsonSupport;
import com.sfaas3.team3.fms.reassign.domain.CellFaultPolicy;
import com.sfaas3.team3.fms.reassign.domain.ManualReassignRequest;
import com.sfaas3.team3.fms.reassign.domain.RejectCode;
import com.sfaas3.team3.fms.task.domain.AgvProgress;
import com.sfaas3.team3.fms.task.domain.Plan;
import com.sfaas3.team3.fms.task.domain.Task;
import com.sfaas3.team3.fms.task.domain.TaskBoard;
import com.sfaas3.team3.fms.task.domain.TaskStatus;
import com.sfaas3.team3.fms.traffic.domain.TrafficManager;
import com.sfaas3.team3.fms.traffic.domain.TrafficManager.Grant;
import com.sfaas3.team3.fms.traffic.domain.TrafficManager.WaitReason;
import com.sfaas3.team3.fms.traffic.domain.TrafficManager.Waiting;
import com.sfaas3.team3.fms.task.domain.TaskType;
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
import tools.jackson.databind.JsonNode;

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
    /** task 별로 마지막에 내보낸 pickup_eta_s(null 이면 맵에 없다). */
    private final Map<String, Integer> lastPickupEta = new HashMap<>();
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
            int releasedCount, boolean charge, int updateId, int firstSeq) {}

    private final Map<String, SentOrder> sentOrders = new HashMap<>();
    /** 점유 때문에 BLOCKED 로 만든 AGV → 그때의 block_cause. */
    private final Map<String, String> trafficBlocked = new HashMap<>();
    /**
     * AGV 를 자기 대기 자리로 보낼 경로(AGV, 지금 노드 → 경로). 없으면 보내지 않는다. 길을 막는 AGV 치우기(#139)와
     * 대기 시간 복귀(T3-92)가 함께 쓴다(setParking 또는 enablePark 가 넣는다).
     */
    private java.util.function.BiFunction<String, String, Optional<List<String>>> parking;
    /**
     * 대기 자리로 가는 중인 AGV → 그 order 의 orderId("PARK-…"). 두 경로(#139 치우기, T3-92 복귀)가 같은 맵을 봐서
     * 한 AGV 에 PARK order 가 둘 나가지 않는다. OnTrack(T3-98)은 이 접두어로 복귀 중을 판단한다.
     */
    private final Map<String, String> parkOrders = new HashMap<>();
    private int parkSeq;
    // 진행 없음 재배정(T3-77). 키는 "task_id|agv_id".
    /** 진행 없음 판정으로 보낸 cancelOrder 의 actionId → 쌍. 결과가 나오면 지운다. */
    private final Map<String, String> stallCancels = new HashMap<>();
    /** 진행 없음 취소를 이미 보낸 쌍. 실패·시간 초과여도 같은 쌍에 다시 보내지 않는다(자동 재시도 없음). */
    private final Set<String> stallTried = new java.util.HashSet<>();
    /** 진행 없음 취소가 끝나 재배정을 기다리는 쌍. 이 기록이 있을 때만 REASSIGN_AGV_STALLED 로 알린다. */
    private final Set<String> stallPairs = new java.util.HashSet<>();
    /** 진행 없음으로 task 를 넘긴 AGV → 격리할 때의 노드. driving=true 한 번 또는 노드가 바뀌면 푼다. */
    private final Map<String, String> stallHolds = new HashMap<>();

    /** 수동 재배정(§3.10): 기존 AGV 의 cancelOrder 가 끝나기를 기다리는 요청(task_id 별 하나). */
    private record PendingManual(String requestMsgId, String newAgv, String cancelActionId) {}

    private final Map<String, PendingManual> manualPending = new HashMap<>();
    /** 셀 고장 재배정: task_id → 보내 둔 cancelOrder 의 actionId. */
    private final Map<String, String> cellFaultPending = new HashMap<>();
    /** AGV 별 마지막 state 의 lastNodeSequenceId(취소 뒤 order 를 이어가는 데 쓴다). */
    private final Map<String, Integer> lastSeqByAgv = new HashMap<>();
    /** AGV 가 state 로 보고한 적 있는 orderId("agv|orderId"). 이전에 수행한 주문의 재사용 여부를 가린다. */
    private final java.util.Set<String> servedOrders = new java.util.HashSet<>();

    /** 충전 관리(T3-44). 켜지 않으면 null 이고 기존과 똑같이 동작한다. */
    private ChargeManager charge;
    private ChargeRouting chargeRouting;
    private int chargeSeq;
    /** AGV 별로 지금 가는 중인 충전 order 의 orderId(MOVING 인 동안만). 실패·취소를 한 번만 처리하려고 쓴다. */
    private final Map<String, String> chargeOrderByAgv = new HashMap<>();

    /** 대기 자리 복귀(T3-92). 켜지 않으면 null 이고 기존과 똑같이 동작한다. */
    private ParkPolicy park;
    /** 새 task 에 쓰려고 복귀 order 를 취소하는 중인 AGV → cancelOrder 의 actionId. */
    private final Map<String, String> parkCancels = new HashMap<>();

    // ---- 2구간 선행 대기(T3-ZZZ): 켜지 않으면 null 이고 기존과 똑같이 동작한다 ----
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(FmsMqttHandler.class);
    /** PARK-STAGE order ID 접두어. OnTrack(T3-98)이 "PARK-" 접두어로 복귀 중(취소해서 쓸 수 있는) AGV 로 센다. */
    public static final String PRESTAGE_ORDER_PREFIX = "PARK-STAGE-";
    private PreStagePolicy preStage;
    private PreStageRoutes preStageRoutes;
    /** 셀 → 마지막으로 푼 선행 대기("AGV 이유"). leg 2 가 다른 AGV 에 붙을 때 이유를 로그로 남기는 데만 쓴다. */
    private final Map<String, String> preStageReleaseOfCell = new java.util.concurrent.ConcurrentHashMap<>();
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
        dispatcher.stalledWhen((taskId, agvId) -> stallPairs.contains(pair(taskId, agvId)));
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

    /**
     * 대기 자리 복귀를 켠다(T3-92). 일·충전 없이 멈춘 AGV 를 대기 시간 뒤 자기 대기 자리로 보낸다. 충전 order 처럼
     * order 만 내고 fms/task·assignment 는 내지 않는다. 운영 기준 "대기 자리 복귀"가 켜짐일 때만 런타임이 부른다.
     */
    public synchronized void enablePark(ParkPolicy policy, BiFunction<String, String, Optional<List<String>>> pathHome) {
        this.park = policy;
        this.parking = pathHome; // #139 setParking 과 같은 필드
    }

    public synchronized boolean parkEnabled() {
        return park != null;
    }

    /**
     * 2구간 선행 대기를 켠다(T3-ZZZ). 셀 START 로 예상 끝을 알고, 끝나기 직전에 쉬는 차체 AGV 를 그 셀 도킹으로 PARK-STAGE order
     * 로 보낸다. 도킹으로 가는 동안 END+OK 가 오면 그 셀의 leg 2 를 그 AGV 몫으로 잡아 둔다(Dispatcher.reservedFor).
     * 정책이 꺼짐이면 아무것도 붙이지 않는다(기존 동작 그대로).
     */
    public synchronized void enablePreStage(PreStagePolicy policy, PreStageRoutes routes) {
        if (policy == null || !policy.enabled() || routes == null) {
            return;
        }
        this.preStage = policy;
        this.preStageRoutes = routes;
        dispatcher.reservedFor(this::heldAgvForLeg2);
    }

    public synchronized boolean preStageEnabled() {
        return preStage != null;
    }

    /**
     * 복귀 order 가 열려 있는가(보냈고 아직 끝나지 않음). 배차에서 뺀다: 출발 전에는 쉬는 AGV 처럼 보여서 task order 를
     * 바로 보내면, AGV 가 복귀 order 를 먼저 받은 경우 "진행 중 다른 주문"으로 거절한다. 필요하면 취소부터 보낸다.
     */
    public synchronized boolean parkOrderOpen(String agvId) {
        return parkOrders.containsKey(agvId);
    }

    public void start() {
        bus.subscribe(Topics.PLAN_RELEASED, (t, p) -> onPlan(p));
        bus.subscribe(Topics.VEHICLE_EVENT, (t, p) -> onVehicleEvent(p));
        bus.subscribe(Topics.EQUIP_STATUS_FILTER, (t, p) -> onEquipStatus(p));
        bus.subscribe(Topics.EQUIP_EVENT_FILTER, (t, p) -> onEquipEvent(p));
        bus.subscribe(Topics.LINE_BF_STATUS, (t, p) -> onLineStatus(p));
        bus.subscribe(Topics.AGV_STATE_FILTER, this::onAgvState);
        bus.subscribe(Topics.AGV_CONNECTION_FILTER, this::onAgvConnection);
        bus.subscribe(Topics.REASSIGN_REQUEST, (t, p) -> onReassignRequest(p));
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
        lastSeqByAgv.put(agvId, sequenceOf(payload));
        if (report.orderId() != null && !report.orderId().isEmpty()) {
            servedOrders.add(agvId + "|" + report.orderId());
        }
        trackParkOrder(report); // PARK order 가 끝났으면 지우고 점유 예약을 놓는다(#139 의 도착 처리 자리)
        trafficOnReport(agvId, report, payload);
        applyLinkChanges(); // 복구(LOST→ONLINE)로 task 가 재개된 뒤에 이 보고의 진행을 반영한다
        boolean cancelSucceeded = applyCommandResults(actions.onReport(report, clock()));
        releaseIfCleared(agvId, report);
        releaseIfMoved(agvId, report);
        reportToCharge(report);
        // 취소가 끝나지 않았거나 방금 성공한 보고는 order 진행(배송 완료 추정)으로 읽지 않는다.
        // 취소가 끝난 AGV 의 state 는 정상 완료와 같은 모양(orderId 유지, 남은 경로 없음)이라 구분할 수 없다.
        if (!cancelSucceeded && actions.openCancel(agvId).isEmpty()) {
            board.onAgvProgress(new AgvProgress(agvId, report.orderId(), report.lastNodeId(), report.driving(),
                    report.orderFinished(), report.loadIds(), report.pendingNodes()));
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
        redirectFaultedCell(st);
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
        notifyPreStage(vehicleNo, stepId, phase, result); // T3-ZZZ: 셀 START·END 를 선행 대기 정책에 알린다(꺼짐이면 아무것도 안 함)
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
        cancelStalled();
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
            cancelled |= stallAfterCancel(c);
            manualAfterCancel(c);
            cellFaultAfterCancel(c);
            parkAfterCancel(c);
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
                    && r.pendingNodes() != null && r.pendingNodes().contains(pickup.get())) {
                board.markReassignable(task.get().taskId());
            }
        }
    }

    // ------------------------------------------------------------------ 진행 없음 재배정 (T3-77)
    private static String pair(String taskId, String agvId) {
        return taskId + "|" + agvId;
    }

    /**
     * 통신은 살아 있는데 빈 채로 서 있는 AGV(FleetRegistry.stallDue, 차체·부품)의 task 가 아직 싣기 전(ASSIGNED·TO_PICKUP)이면
     * cancelOrder 를 보낸다. 같은 task·AGV 쌍에는 한 번만 보낸다. 셀 고장·수동 재배정이 이미 취소를 기다리는 task 와
     * 다른 취소가 열려 있는 AGV 는 건드리지 않는다(그 경로의 취소를 진행 없음으로 착각하지 않게).
     */
    private void cancelStalled() {
        for (FleetRegistry.AgvSnapshot s : fleet.snapshots()) {
            if (!fleet.stallDue(s.agvId())) {
                continue;
            }
            // 차체 운반·키트 공급 모두. 다른 AGV 는 Dispatcher 가 같은 종류(BODY/PARTS)에서만 고른다
            Optional<Task> task = board.activeTaskOf(s.agvId()).filter(t -> (t.type() == TaskType.BODY_TRANSFER
                    || t.type() == TaskType.KIT_SUPPLY)
                    && (t.status() == TaskStatus.ASSIGNED || t.status() == TaskStatus.TO_PICKUP));
            if (task.isEmpty()) {
                continue;
            }
            String key = pair(task.get().taskId(), s.agvId());
            if (stallTried.contains(key) || cellFaultPending.containsKey(task.get().taskId())
                    || manualPending.containsKey(task.get().taskId()) || actions.openCancel(s.agvId()).isPresent()) {
                continue;
            }
            Request r = request(s.agvId(), ActionType.CANCEL_ORDER);
            if (r.published()) { // 이번에 새로 보낸 것만 진행 없음 취소로 기억한다
                stallTried.add(key);
                stallCancels.put(r.actionId(), key);
            }
        }
    }

    /**
     * 진행 없음 취소의 결과. 성공 + 적재 없음이면 재배정 대기로 표시한다. AGV 가 진행 중 order 가 없다고 답한 경우
     * (FAILED + noOrderToCancel, 11/18 F 모양: AGV 는 order 를 끝냈는데 FMS 는 픽업 전)도 그 보고가 적재 없음·정지이면
     * 취소 성공과 같이 다룬다. 단 AGV 가 그 task 의 하역 노드에 서 있으면 이미 배송했을 수 있어 넘기지 않는다(사람이 확인).
     * 다른 실패·시간 초과는 지금처럼 재배정하지 않는다.
     * @return 이번에 task 를 막았으면(F 모양) true. 그 보고를 order 진행으로 읽지 않게 한다
     */
    private boolean stallAfterCancel(Command c) {
        if (c.type() != ActionType.CANCEL_ORDER || !c.status().done() || !stallCancels.containsKey(c.actionId())) {
            return false;
        }
        String key = stallCancels.remove(c.actionId());
        boolean blockedNow = false;
        if (c.status() == Status.SUCCEEDED) {
            if (c.loaded()) {
                return false; // 적재 중 취소는 자동 재배정하지 않는다(§3.9 4번)
            }
        } else if (c.status() == Status.FAILED && InstantActionTracker.NO_ORDER_TO_CANCEL.equals(c.reason())) {
            Optional<AgvReport> last = fleet.lastReport(c.agvId());
            if (last.isEmpty() || last.get().loaded() || last.get().driving()) {
                return false;
            }
            Optional<String> dropoff = board.task(c.orderId()).flatMap(board::dropoffNodeOf);
            if (dropoff.isPresent() && dropoff.get().equals(last.get().lastNodeId())) {
                return false; // 하역 노드에서 order 를 끝냈다: 배송을 마쳤을 수 있다
            }
            board.block(c.agvId(), ORDER_CANCELLED);
            blockedNow = true;
        } else {
            return false;
        }
        Optional<Task> t = board.task(c.orderId()).filter(x -> x.status() == TaskStatus.BLOCKED
                && ORDER_CANCELLED.equals(x.blockCause()) && c.agvId().equals(x.agvId())
                && (x.suspendedStatus() == TaskStatus.ASSIGNED || x.suspendedStatus() == TaskStatus.TO_PICKUP));
        if (t.isPresent() && board.markReassignable(t.get().taskId())) {
            stallPairs.add(key);
        }
        return blockedNow;
    }

    /** 진행 없음으로 격리한 AGV 가 driving=true 를 한 번 보고하거나 노드가 바뀌면 다시 후보로 돌린다. */
    private void releaseIfMoved(String agvId, AgvReport r) {
        if (!stallHolds.containsKey(agvId)) {
            return;
        }
        String heldAt = stallHolds.get(agvId);
        if (r.driving() || (r.lastNodeId() != null && !r.lastNodeId().equals(heldAt))) {
            stallHolds.remove(agvId);
            if (!staleAgvs.containsKey(agvId)) { // 통신 끊김 경로의 격리는 그 경로가 푼다
                fleet.release(agvId);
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

    // ------------------------------------------------------------------ 수동 재배정 (T3-27, §3.10 제안)
    /**
     * `fms/reassign-request`. 거절 사유가 있으면 `fms/reassign-result` 로 답하고 아무것도 바꾸지 않는다. 온라인 AGV 의 task 는
     * 먼저 cancelOrder 를 보내고, FINISHED + 적재 없음 + 빈 경로가 확인된 뒤에만 새 AGV 에 order 를 보낸다(§3.9 규칙 4).
     * 끊긴 AGV 의 task 는 §3.9 4-1 조건을 이미 만족해 재배정 대기 중일 때만 바로 넘긴다.
     */
    public synchronized void onReassignRequest(String payload) {
        ManualReassignRequest req;
        try {
            req = ReassignRequestParser.parse(payload);
        } catch (RuntimeException e) { // 답할 곳(msg_id·task_id)을 모르는 메시지
            malformed++;
            return;
        }
        if (isDuplicate(req.msgId())) {
            return;
        }
        Task t = board.task(req.taskId()).orElse(null);
        if (t == null) {
            rejectManual(req.msgId(), req.taskId(), RejectCode.TASK_NOT_FOUND, "알 수 없는 task");
            return;
        }
        if (t.status().isTerminal()) {
            rejectManual(req.msgId(), t.taskId(), RejectCode.TASK_NOT_REASSIGNABLE, "이미 " + t.status());
            return;
        }
        if (req.agvId() == null || fleet.snapshot(req.agvId()).isEmpty()) {
            rejectManual(req.msgId(), t.taskId(), RejectCode.AGV_NOT_FOUND, "알 수 없는 AGV");
            return;
        }
        if (req.expectedRevision() != null && req.expectedRevision() != t.revision()) {
            rejectManual(req.msgId(), t.taskId(), RejectCode.STALE_REVISION, "현재 revision " + t.revision());
            return;
        }
        String old = t.agvId();
        if (old == null) {
            rejectManual(req.msgId(), t.taskId(), RejectCode.TASK_NOT_REASSIGNABLE, "아직 AGV 가 정해지지 않았다");
            return;
        }
        if (req.agvId().equals(old)) {
            rejectManual(req.msgId(), t.taskId(), RejectCode.SAME_AGV, "지금 맡은 AGV 와 같다");
            return;
        }
        if (manualPending.containsKey(t.taskId()) || actions.openCancel(old).isPresent()) {
            rejectManual(req.msgId(), t.taskId(), RejectCode.CANCEL_PENDING, "취소 확인 전");
            return;
        }
        FleetRegistry.AgvSnapshot oldSnap = fleet.snapshot(old).orElse(null);
        boolean oldLost = oldSnap != null && oldSnap.link() == Link.LOST;
        boolean oldLoaded = fleet.lastReport(old).map(AgvReport::loaded).orElse(false);
        boolean cancelFirst = false;
        if (t.status() == TaskStatus.BLOCKED) {
            String cause = t.blockCause();
            if (ORDER_CANCELLED_LOADED.equals(cause)) {
                rejectManual(req.msgId(), t.taskId(), RejectCode.LOADED, "기존 AGV 가 적재 중");
                return;
            }
            boolean cancelled = ORDER_CANCELLED.equals(cause);
            if (!cancelled && !(AGV_LOST.equals(cause) && oldLost && t.reassignable())) {
                boolean lost = AGV_LOST.equals(cause);
                rejectManual(req.msgId(), t.taskId(),
                        lost ? RejectCode.AGV_NOT_AVAILABLE : RejectCode.TASK_NOT_REASSIGNABLE,
                        lost ? "끊긴 AGV 의 재배정 조건(§3.9 4-1)을 아직 만족하지 않는다" : "막힌 이유: " + cause);
                return;
            }
        } else {
            boolean loadStage = t.status() == TaskStatus.LOADING || t.status() == TaskStatus.TO_DROPOFF
                    || t.status() == TaskStatus.UNLOADING;
            if (oldLost || oldSnap == null || oldSnap.link() != Link.ONLINE) {
                rejectManual(req.msgId(), t.taskId(), RejectCode.AGV_NOT_AVAILABLE, "기존 AGV 와 통신할 수 없다");
                return;
            }
            if (oldLoaded || loadStage) {
                rejectManual(req.msgId(), t.taskId(), RejectCode.LOADED, "기존 AGV 가 적재 중이거나 싣는 단계 이후");
                return;
            }
            cancelFirst = true;
        }
        if (dispatcher.planManual(board, fleet, t, req.agvId()).isEmpty()) {
            rejectManual(req.msgId(), t.taskId(), RejectCode.AGV_NOT_AVAILABLE, req.agvId() + " 는 지금 받을 수 없다");
            return;
        }
        if (firstSequenceFor(req.agvId(), t.taskId()) < 0) {
            rejectManual(req.msgId(), t.taskId(), RejectCode.AGV_NOT_AVAILABLE,
                    req.agvId() + " 는 이 주문을 이전에 수행하고 다른 주문으로 넘어가 이어 받을 수 없다");
            return;
        }
        if (!cancelFirst) {
            executeManual(req.msgId(), t, req.agvId());
            return;
        }
        Request cancel = request(old, ActionType.CANCEL_ORDER);
        if (cancel.rejection() != null) {
            rejectManual(req.msgId(), t.taskId(), RejectCode.AGV_NOT_AVAILABLE,
                    "취소를 보낼 수 없다: " + cancel.rejection());
            return;
        }
        manualPending.put(t.taskId(), new PendingManual(req.msgId(), req.agvId(), cancel.actionId()));
    }

    /** 수동 재배정이 기다리던 cancelOrder 의 결과를 본다(applyCommandResults 에서 명령마다 부른다). */
    private void manualAfterCancel(Command c) {
        if (c.type() != ActionType.CANCEL_ORDER || !c.status().done() || c.orderId() == null) {
            return;
        }
        PendingManual p = manualPending.get(c.orderId());
        if (p == null || !c.actionId().equals(p.cancelActionId())) {
            return;
        }
        manualPending.remove(c.orderId());
        if (c.status() != Status.SUCCEEDED) {
            rejectManual(p.requestMsgId(), c.orderId(), RejectCode.CANCEL_PENDING, "취소가 확인되지 않았다: " + c.reason());
        } else if (c.loaded()) {
            rejectManual(p.requestMsgId(), c.orderId(), RejectCode.LOADED, "취소 뒤에도 loads 가 남아 있다");
        } else {
            board.task(c.orderId()).ifPresent(t -> executeManual(p.requestMsgId(), t, p.newAgv()));
        }
    }

    /** 새 AGV 에 같은 orderId 로 order 를 낸다(sequenceId 0, 더 큰 orderUpdateId). 그 사이 못 받게 됐으면 거절한다. */
    private void executeManual(String requestMsgId, Task t, String newAgv) {
        Optional<Assignment> plan = dispatcher.planManual(board, fleet, t, newAgv);
        if (plan.isEmpty()) {
            rejectManual(requestMsgId, t.taskId(), RejectCode.AGV_NOT_AVAILABLE, newAgv + " 는 지금 받을 수 없다");
            return;
        }
        int firstSeq = firstSequenceFor(newAgv, t.taskId());
        if (firstSeq < 0) {
            rejectManual(requestMsgId, t.taskId(), RejectCode.AGV_NOT_AVAILABLE,
                    newAgv + " 는 이 주문을 이전에 수행하고 다른 주문으로 넘어가 이어 받을 수 없다");
            return;
        }
        String prev = t.agvId();
        board.manualReassign(t.taskId(), newAgv);
        if (prev != null && fleet.snapshot(prev).map(s -> s.link() == Link.LOST).orElse(false)) {
            staleAgvs.putIfAbsent(prev, new StaleOrder(t.taskId())); // 돌아오면 다른 order 보다 먼저 취소(§3.9 4-1)
            fleet.quarantine(prev);
        }
        Assignment a = plan.get();
        if (prev != null && fleet.snapshot(prev).map(s -> s.link() != Link.LOST).orElse(false)) {
            trafficRelease(prev, t.taskId()); // 취소가 끝난 이전 AGV: 옛 앞길 예약을 놓는다(끊긴 AGV 는 취소가 확인될 때까지 유지)
        }
        fleet.restartStallTimer(a.agvId());
        publishResume(a, t, firstSeq, true);
        RemainingTime rt = messages.remaining(a);
        remainingByTask.put(t.taskId(), rt);
        lastEta.put(t.taskId(), rt.atAssignment());
        bus.publish(Topics.FMS_ASSIGNMENT, messages.assignment(a));
        publishChanges();
    }

    /**
     * 새 AGV 에 보낼 첫 노드의 sequenceId. 이 orderId 를 처음 받으면 0. 이 AGV 가 이 orderId 를 수행한 적이 있고 지금도 그
     * orderId 의 state 를 보고하면 그 lastNodeSequenceId 부터 이어 간다(시뮬레이터가 0 을 거절한다). 수행한 적은 있는데
     * 다른 주문으로 넘어갔거나 sequence 를 모르면 지원하지 못해 -1.
     */
    private int firstSequenceFor(String agvId, String taskId) {
        boolean served = servedOrders.contains(agvId + "|" + taskId);
        if (!served) {
            return 0;
        }
        boolean same = fleet.lastReport(agvId).map(r -> taskId.equals(r.orderId())).orElse(false);
        Integer seq = lastSeqByAgv.get(agvId);
        return same && seq != null ? seq : -1;
    }

    private void rejectManual(String requestMsgId, String taskId, RejectCode code, String detail) {
        bus.publish(Topics.FMS_REASSIGN_RESULT, messages.reassignRejected(requestMsgId, taskId, code.name(), detail));
    }

    // ------------------------------------------------------------------ 셀 고장 재배정 (T3-27)
    /**
     * 설비 상태가 FAULT 이면 그 셀을 도착지로 가는 task(하역 도착 전)의 도착지를 S4 로 바꾼다. 현재 AGV 에 cancelOrder 를 먼저
     * 보내고, FINISHED 가 확인되면 같은 orderId·더 큰 orderUpdateId 로 현재 노드에서 S4 까지 order 를 낸다(§3.9 규칙 3).
     * S4 가 안 되면 옮기지 않고 task 를 BLOCKED(CELL_FAULT)로 둔다. FAULT 가 아닌 상태는 무시하고, 복구돼도 되돌리지 않는다.
     * 같은 FAULT 상태가 반복해서 와도 이미 진행 중이거나 막힌 task 는 다시 건드리지 않는다.
     */
    private void redirectFaultedCell(EquipStatus st) {
        if (!st.faulted()) {
            return;
        }
        String zone = zoneOf(st.equipId());
        boolean changed = false;
        for (Task t : board.tasks()) {
            if (!CellFaultPolicy.isAffected(t, zone) || cellFaultPending.containsKey(t.taskId())
                    || manualPending.containsKey(t.taskId())) {
                continue;
            }
            if (!CellFaultPolicy.fallbackUsable(zone, effectiveCell(CellFaultPolicy.FALLBACK_CELL), board.reservedCells())) {
                changed |= !board.blockTask(t.taskId(), CellFaultPolicy.CELL_FAULT).isEmpty();
                continue;
            }
            Optional<FleetRegistry.AgvSnapshot> snap = fleet.snapshot(t.agvId());
            if (snap.isEmpty() || snap.get().link() != Link.ONLINE) {
                continue; // 끊긴 AGV 는 취소를 받을 수 없다: 통신 끊김 경로(§3.9 4-1)가 다룬다
            }
            Request r = request(t.agvId(), ActionType.CANCEL_ORDER);
            if (r.rejection() == null) {
                cellFaultPending.put(t.taskId(), r.actionId());
            }
        }
        if (changed) {
            publishChanges();
        }
    }

    /** 셀 고장 재배정이 기다리던 cancelOrder 의 결과를 본다. 취소가 안 끝나면 그대로 두고, 다음 FAULT 상태 때 다시 시도한다. */
    private void cellFaultAfterCancel(Command c) {
        if (c.type() != ActionType.CANCEL_ORDER || !c.status().done() || c.orderId() == null
                || !c.actionId().equals(cellFaultPending.get(c.orderId()))) {
            return;
        }
        cellFaultPending.remove(c.orderId());
        if (c.status() == Status.SUCCEEDED) {
            board.task(c.orderId()).ifPresent(this::executeCellRedirect);
        }
    }

    private void executeCellRedirect(Task t) {
        String agv = t.agvId();
        TaskStatus suspended = t.suspendedStatus();
        Optional<AgvReport> last = fleet.lastReport(agv);
        if (suspended == null || last.isEmpty()) {
            return;
        }
        // 단계(suspended)가 늦을 수 있으므로 취소 완료 보고의 실제 loads 를 본다. 이미 실었으면 출발지를 다시 거치지 않는다.
        // 싣지 않았는데 단계가 싣고 가는 중이면 근거가 맞지 않아 옮기지 않고 CELL_FAULT 로 남긴다.
        boolean loaded = last.get().loaded();
        boolean consistent = loaded || suspended != TaskStatus.TO_DROPOFF;
        Optional<Assignment> plan = Optional.empty();
        if (consistent && CellFaultPolicy.fallbackUsable(t.destination(), effectiveCell(CellFaultPolicy.FALLBACK_CELL),
                board.reservedCells())) {
            plan = dispatcher.planRedirect(t, agv, last.get().lastNodeId(), CellFaultPolicy.FALLBACK_CELL, !loaded);
        }
        if (plan.isEmpty()) { // 그 사이 S4 를 못 쓰게 됐다: 취소는 끝났지만 옮기지 못하고 CELL_FAULT 로 알린다
            board.setBlockCause(t.taskId(), CellFaultPolicy.CELL_FAULT);
            publishChanges();
            return;
        }
        board.redirectToCell(t.taskId(), CellFaultPolicy.FALLBACK_CELL, loaded ? TaskStatus.TO_DROPOFF : null);
        Assignment a = plan.get();
        Integer seq = lastSeqByAgv.get(agv);
        fleet.restartStallTimer(agv);
        publishResume(a, t, seq == null ? 0 : seq, !loaded);
        RemainingTime rt = messages.remaining(a);
        remainingByTask.put(t.taskId(), rt);
        lastEta.put(t.taskId(), rt.atAssignment());
        bus.publish(Topics.FMS_ASSIGNMENT, messages.assignment(a));
        publishChanges();
    }

    /** state 의 lastNodeSequenceId(취소 뒤 같은 AGV 에서 order 를 이어갈 때 쓴다). 없으면 null. */
    private static Integer sequenceOf(String payload) {
        try {
            JsonNode n = JsonSupport.readObject(payload).get("lastNodeSequenceId");
            return n != null && n.isIntegralNumber() && n.canConvertToInt() ? n.asInt() : null;
        } catch (RuntimeException e) {
            return null;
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
            sentOrders.put(o.agvId(), new SentOrder(orderId, List.copyOf(path.get()), List.of(), g.grantedCount(), true, 0, 0));
        }
    }

    private void afterChange() {
        issueChargeOrders();
        reconcilePreStage(); // T3-ZZZ 배차 전에: 잡아 둔 leg 2 가 아직 유효한 선행 대기 AGV 만 기다리게
        Round round = dispatcher.dispatch(board, fleet, this::effectiveCell);
        for (Assignment a : round.assignments()) {
            if (a.reason() == Dispatcher.AssignmentReason.REASSIGN_AGV_LOST && a.task().prevAgvId() != null) {
                staleAgvs.putIfAbsent(a.task().prevAgvId(), new StaleOrder(a.task().taskId()));
                fleet.quarantine(a.task().prevAgvId()); // 돌아와도 취소가 끝날 때까지 후보가 아니다
                // 점유 예약은 놓지 않는다: 끊긴 AGV 가 간선 어디에 있는지 모른다(취소가 확인될 때까지 releaseIfCleared 에서 놓는다)
            }
            if (a.reason() == Dispatcher.AssignmentReason.REASSIGN_AGV_STALLED && a.task().prevAgvId() != null) {
                String prev = a.task().prevAgvId();
                stallPairs.remove(pair(a.task().taskId(), prev));
                fleet.quarantine(prev); // 같은 자리에서 다시 멈추지 않게, 움직인 증거가 있을 때까지 후보에서 뺀다
                stallHolds.put(prev, fleet.lastReport(prev).map(AgvReport::lastNodeId).orElse(null));
            }
            fleet.restartStallTimer(a.agvId()); // 진행 없음은 order 를 보낸 때부터 잰다
            preStageAfterAssignment(a);         // T3-ZZZ: 선행 대기 AGV 가 일을 받았으면 끝낸다(배정은 기존 Dispatcher 그대로)
            publishOrder(a);
            RemainingTime rt = messages.remaining(a);
            remainingByTask.put(a.task().taskId(), rt);
            lastEta.put(a.task().taskId(), rt.atAssignment());
            bus.publish(Topics.FMS_ASSIGNMENT, messages.assignment(a));
        }
        syncTrafficWaits();
        evictIdleBlockers();   // 점유 켬: 남의 길을 막는 쉬는 AGV 는 대기 시간 없이 바로 대기 자리로
        preemptParking(round); // 쉬는 AGV 가 없어 기다리는 task 가 있으면 복귀 중 AGV 를 멈춘다
        issuePreStageOrders(); // T3-ZZZ 복귀보다 먼저: 선행 대기로 고른 AGV 가 같은 순간 대기 자리로 가지 않게
        issueParkOrders();     // 충전·배차 다음: 같은 순간에 일이나 충전이 있으면 복귀하지 않는다
        publishChanges();
    }

    // ------------------------------------------------------------------ 대기 자리 복귀 (T3-92)
    /**
     * PARK order 가 끝났으면 지우고 점유 예약을 놓는다(점유 꺼짐이면 놓을 것 없음). (1) 이 order 를 받아서 남은 경로 없이
     * 멈췄다(집 도착, 또는 집이 아닌 곳에서 끝남. 집이 아니면 조건대로 대기 시간 뒤 다시 본다) (2) 받기 전인데 오류가 생겼다(거절).
     */
    private void trackParkOrder(AgvReport r) {
        String id = parkOrders.get(r.agvId());
        if (id == null) {
            return;
        }
        boolean ended = id.equals(r.orderId()) && r.routeEmpty() && !r.driving();
        boolean rejected = !id.equals(r.orderId()) && r.errorCount() > 0;
        if (ended || rejected) {
            parkOrders.remove(r.agvId());
            trafficRelease(r.agvId(), id); // 대기 자리에 닿았거나 끝났다: 앞길 예약을 놓는다(서 있는 노드는 남는다)
        }
    }

    /**
     * 지금 집으로 보내도 되는가. 하나라도 아니면 대기 시간을 처음부터 다시 잰다.
     * 통신 정상·오류 없음·멈춤·위치 앎 / task 없음(차체·키트) / 충전 관련 없음 / 재배정·즉시 명령 정리 중 아님 /
     * 이미 복귀 중 아님 / 집이 아님.
     */
    private boolean parkEligible(FleetRegistry.AgvSnapshot s) {
        if (!freeForIdleMove(s)) {
            return false;
        }
        if (preStage != null && preStage.isStaged(s.agvId())) {
            return false; // T3-ZZZ: 선행 대기 중에는 대기 자리로 돌아가지 않는다(풀리면 다시 이 규칙을 따른다)
        }
        Optional<String> home = park.homeOf(s.agvId());
        return home.isPresent() && !home.get().equals(s.lastNodeId());
    }

    /**
     * 일 없는 이동(대기 자리 복귀 T3-92, 선행 대기 T3-ZZZ)을 시켜도 되는가. parkEligible 에서 뽑았고 검사는 그대로다.
     * 통신 정상·오류 없음·멈춤·위치 앎 / task 없음 / 충전 관련 없음 / 재배정·즉시 명령 정리 중 아님 / PARK order 없음.
     */
    private boolean freeForIdleMove(FleetRegistry.AgvSnapshot s) {
        String agv = s.agvId();
        if (!s.idle() || board.activeTaskOf(agv).isPresent() || board.busyAgvs().contains(agv)) {
            return false;
        }
        if ((charge != null && charge.state(agv) != ChargeState.NONE) || chargeOrderByAgv.containsKey(agv)) {
            return false; // 충전이 먼저(충전 관리가 같은 afterChange 에서 먼저 판단한다)
        }
        if (fleet.isQuarantined(agv) || staleAgvs.containsKey(agv) || stallHolds.containsKey(agv)
                || manualPending.values().stream().anyMatch(m -> agv.equals(m.newAgv()))) {
            return false; // 재배정 정리 중
        }
        for (ActionType type : ActionType.values()) {
            if (actions.open(agv, type).isPresent()) {
                return false; // 일시정지·재개·취소 결과를 기다리는 중
            }
        }
        return !parkOrders.containsKey(agv);
    }

    /** 조건이 대기 시간 동안 이어진 AGV 에게 자기 대기 자리로 가는 order 를 낸다. AGV ID 순(결정적). */
    private void issueParkOrders() {
        if (park == null) {
            return;
        }
        List<FleetRegistry.AgvSnapshot> snaps = new java.util.ArrayList<>(fleet.snapshots());
        snaps.sort(java.util.Comparator.comparing(FleetRegistry.AgvSnapshot::agvId));
        for (FleetRegistry.AgvSnapshot s : snaps) {
            if (!park.due(s.agvId(), parkEligible(s), clock())) {
                continue;
            }
            Optional<List<String>> path = parking == null ? Optional.empty() : parking.apply(s.agvId(), s.lastNodeId());
            if (path.isEmpty() || path.get().size() < 2) {
                continue; // 갈 길이 없다: 다음 판단에서 다시 본다
            }
            if (sendParkOrder(s.agvId(), nextParkOrderId(s.agvId()), path.get())) {
                park.sent(s.agvId());
            }
        }
    }

    /** PARK order ID. 두 경로(#139 치우기, T3-92 복귀)가 같은 규칙: PARK-{agv}-{ms}-{seq} */
    private String nextParkOrderId(String agvId) {
        return "PARK-" + agvId + "-" + clock().toEpochMilli() + "-" + (++parkSeq);
    }

    /**
     * PARK order 를 내보내는 한 곳(#139 치우기, T3-92 복귀). 점유 꺼짐이면 지금과 같은 전 구간 확정 order. 켜짐이면
     * 충전 order 처럼 점유의 허가를 받아 허가된 걸음까지만 확정하고, 이후 허가 갱신은 applyGrants 가 이어 보낸다.
     *
     * @return 보냈으면 true(parkOrders 에 넣음). 점유가 켜져 있는데 한 걸음도 나갈 허가가 없으면 false(다음 판단에서 다시)
     */
    private boolean sendParkOrder(String agvId, String orderId, List<String> path) {
        if (traffic == TrafficManager.NONE) {
            bus.publish(Topics.agvOrder(agvId), orders.build(agvId, orderId, path));
        } else {
            Grant g = traffic.request(agvId, orderId, path); // 복귀도 점유의 허가·갱신·해제를 거친다
            if (g.grantedCount() < 2) {
                traffic.release(agvId);
                return false;
            }
            bus.publish(Topics.agvOrder(agvId), orders.build(agvId, orderId, path, 0, g.grantedCount(), List.of()));
            sentOrders.put(agvId, new SentOrder(orderId, List.copyOf(path), List.of(), g.grantedCount(), true, 0, 0));
        }
        parkOrders.put(agvId, orderId);
        return true;
    }

    /**
     * 쉬는 AGV 가 없어 기다리는 task(NO_IDLE_AGV)가 있으면, 같은 종류의 복귀 중 AGV 에 cancelOrder 를 보낸다.
     * 기다리는 task 수만큼(이미 취소 중인 대수는 뺀다). 취소가 끝나 멈추면 쉬는 AGV 가 되어 기존 배차가 task 를 준다.
     * 쉬는 AGV 가 있으면 그 AGV 가 배정되므로 여기까지 오지 않는다(가정: 복귀 중 AGV 를 일부러 고르지 않음).
     */
    private void preemptParking(Round round) {
        if ((park == null && preStage == null) || parkOrders.isEmpty()) { // T3-ZZZ: 선행 대기만 켜도 동작
            return;
        }
        Map<AgvType, Integer> waiting = new java.util.EnumMap<>(AgvType.class);
        for (Dispatcher.Waiting w : round.waiting()) {
            if (Dispatcher.NO_IDLE_AGV.equals(w.reason())) {
                board.task(w.taskId()).ifPresent(t -> waiting.merge(wantedType(t), 1, Integer::sum));
            }
        }
        for (Map.Entry<AgvType, Integer> e : waiting.entrySet()) {
            long cancelling = parkCancels.keySet().stream().filter(a -> typeOfAgv(a).orElse(null) == e.getKey()).count();
            long need = e.getValue() - cancelling;
            for (String agv : new java.util.TreeSet<>(parkOrders.keySet())) {
                if (need <= 0) {
                    break;
                }
                boolean online = fleet.snapshot(agv).map(s -> s.link() == Link.ONLINE).orElse(false);
                if (parkCancels.containsKey(agv) || typeOfAgv(agv).orElse(null) != e.getKey() || !online
                        || actions.openCancel(agv).isPresent()
                        || waitedForByReadyLeg2(agv)) { // T3-ZZZ: leg 2 가 이 AGV 를 기다리면 멈추지 않는다
                    continue;
                }
                Command c = actions.issue(agv, ActionType.CANCEL_ORDER, parkOrders.get(agv), clock());
                bus.publish(Topics.agvInstantActions(agv),
                        orders.instantAction(agv, c.actionId(), ActionType.CANCEL_ORDER.wire()));
                parkCancels.put(agv, c.actionId());
                need--;
            }
        }
    }

    /** AGV 종류. 복귀 정책이 있으면 그것, 없으면 선행 대기 정책에서 읽는다(둘 다 기준정보의 AGV 종류). */
    private Optional<AgvType> typeOfAgv(String agv) {
        Optional<AgvType> t = park == null ? Optional.empty() : park.typeOf(agv);
        return t.isPresent() || preStage == null ? t : preStage.typeOf(agv);
    }

    // ------------------------------------------------------------------ 2구간 선행 대기 (T3-ZZZ)
    // 판단은 PreStagePolicy(순수 Java)가 하고, 여기서는 상태를 모아 알려 주고 order 를 보내기만 한다.

    /** 셀 START·END 를 알린다. 그 차가 배정된 셀(leg 1 목적지)의 단계만 본다. */
    private void notifyPreStage(String vehicleNo, String stepId, String phase, String result) {
        if (preStage == null || vehicleNo == null || stepId == null) {
            return;
        }
        Optional<Task> leg1 = board.tasks().stream().filter(t -> t.type() == TaskType.BODY_TRANSFER && t.leg() == 1
                && vehicleNo.equals(t.vehicleNo())).findFirst();
        if (leg1.isEmpty() || !stepId.equals(leg1.get().destination())) {
            return;
        }
        if ("START".equals(phase)) {
            // 시작 시각 = FMS 가 START 를 받은 시각(이벤트 ts 는 읽지 않는다, 계획 D3)
            if (preStage.onStart(stepId, vehicleNo, leg1.get().spec(), clock())) {
                LOG.info("prestage start cell={} vehicle={} expectedEnd={}", stepId, vehicleNo,
                        preStage.expectedEnd(stepId).map(Object::toString).orElse("unknown(cycle)"));
            }
        } else if ("END".equals(phase)) {
            preStage.onEnd(stepId, vehicleNo, "OK".equals(result)).ifPresent(this::logReleased);
        }
    }

    /** Dispatcher.reservedFor: END+OK 로 준비된 leg 2 는 그 셀의 선행 대기 AGV 몫이다. 없으면 null(기존 규칙). */
    private String heldAgvForLeg2(String taskId) {
        if (preStage == null) {
            return null;
        }
        Task t = board.task(taskId).orElse(null);
        if (t == null || t.type() != TaskType.BODY_TRANSFER || t.leg() != 2 || t.status() != TaskStatus.PLANNED
                || t.source() == null) {
            return null;
        }
        return preStage.stagedAgvOf(t.source()).orElse(null);
    }

    /** 이 AGV 가 선행 대기 중인 셀의 leg 2 가 준비돼 이 AGV 를 기다리는가(복귀 중 끊기에서 빼려고). */
    private boolean waitedForByReadyLeg2(String agv) {
        if (preStage == null) {
            return false;
        }
        Optional<String> cell = preStage.cellOf(agv);
        return cell.isPresent() && board.readyTasks().stream().anyMatch(t -> t.type() == TaskType.BODY_TRANSFER
                && t.leg() == 2 && cell.get().equals(t.source()));
    }

    /**
     * 선행 대기가 아직 유효한지 본다. 시간이 지났거나(도착 한도·작업 제한 시간), 그 AGV 가 후보에서 빠지는 상태(통신 끊김·task·
     * 충전·재배정 정리)이거나, PARK-STAGE order 가 도킹이 아닌 곳에서 끝났으면(거절·취소) 푼다. 도킹에서 끝났으면 도착으로 표시한다.
     */
    private void reconcilePreStage() {
        if (preStage == null) {
            return;
        }
        preStage.expire(clock()).forEach(this::logReleased);
        for (String agv : preStage.stagedAgvs()) {
            String reason = stagedInvalidReason(agv);
            if (reason != null) {
                preStage.release(agv, reason).ifPresent(this::logReleased);
            } else if (!parkOrders.containsKey(agv) && !preStage.hasArrived(agv)) {
                preStage.arrived(agv); // stagedInvalidReason 이 null 이고 order 가 닫혔다 = 도킹에 있다
                LOG.info("prestage arrived agv={} cell={}", agv, preStage.cellOf(agv).orElse(null));
            }
        }
    }

    /** 선행 대기를 풀어야 하는 이유. 유효하면 null. */
    private String stagedInvalidReason(String agv) {
        Optional<FleetRegistry.AgvSnapshot> snap = fleet.snapshot(agv);
        if (snap.isEmpty() || snap.get().link() != Link.ONLINE) {
            return "LINK_LOST";
        }
        if (board.activeTaskOf(agv).isPresent() || board.busyAgvs().contains(agv)) {
            return "TASK_ASSIGNED";
        }
        if ((charge != null && charge.state(agv) != ChargeState.NONE) || chargeOrderByAgv.containsKey(agv)) {
            return "CHARGE";
        }
        if (fleet.isQuarantined(agv) || staleAgvs.containsKey(agv) || stallHolds.containsKey(agv)
                || manualPending.values().stream().anyMatch(m -> agv.equals(m.newAgv()))) {
            return "REASSIGN";
        }
        String open = parkOrders.get(agv);
        if (open != null && !open.equals(preStage.orderOf(agv).orElse(null))) {
            return "OTHER_PARK_ORDER"; // 치우기(#139) 등 다른 PARK order 가 나갔다
        }
        if (open == null && !atStagedDock(agv, snap.get())) {
            return "ORDER_ENDED_OFF_DOCK"; // 거절·취소·도킹 밖에서 끝남
        }
        return null;
    }

    private boolean atStagedDock(String agv, FleetRegistry.AgvSnapshot snap) {
        Optional<String> dock = preStage.cellOf(agv).flatMap(preStageRoutes::dockOf);
        return dock.isPresent() && dock.get().equals(snap.lastNodeId());
    }

    /** 배정 뒤: 선행 대기 AGV 가 일을 받았으면 끝낸다. leg 2 가 다른 AGV 에 붙으면 이유를 로그로 남긴다(배정은 바꾸지 않음). */
    private void preStageAfterAssignment(Assignment a) {
        if (preStage == null) {
            return;
        }
        Task t = a.task();
        boolean leg2 = t.type() == TaskType.BODY_TRANSFER && t.leg() == 2 && t.source() != null;
        Optional<String> stagedCell = preStage.cellOf(a.agvId());
        if (stagedCell.isPresent()) {
            boolean own = leg2 && stagedCell.get().equals(t.source());
            preStage.release(a.agvId(), own ? "LEG2_ASSIGNED" : "OTHER_TASK").ifPresent(r -> {
                if (own) {
                    LOG.info("prestage leg2 task={} cell={} -> staged agv={} pickupM={}", t.taskId(), r.cellId(),
                            a.agvId(), a.pickupDistanceM());
                } else {
                    logReleased(r);
                }
            });
            if (own) {
                preStageReleaseOfCell.remove(t.source());
                return;
            }
        }
        if (!leg2) {
            return;
        }
        Optional<String> staged = preStage.stagedAgvOf(t.source());
        if (staged.isPresent()) { // 잡아 둔 AGV 를 Dispatcher 가 쓸 수 없다고 봤다(통신 끊김·격리)
            LOG.info("prestage leg2 task={} cell={} -> agv={} instead of staged agv={} (reserved agv not usable)",
                    t.taskId(), t.source(), a.agvId(), staged.get());
            preStage.release(staged.get(), "LEG2_TO_OTHER").ifPresent(this::logReleased);
        } else {
            String released = preStageReleaseOfCell.remove(t.source());
            if (released != null) {
                LOG.info("prestage leg2 task={} cell={} -> agv={} (staged released earlier: {})", t.taskId(),
                        t.source(), a.agvId(), released);
            }
        }
    }

    private void logReleased(Released r) {
        LOG.info("prestage release agv={} cell={} reason={}", r.agvId(), r.cellId(), r.reason());
        preStageReleaseOfCell.put(r.cellId(), r.agvId() + " " + r.reason());
    }

    /** 정책이 고른 AGV 에게 그 셀 도킹으로 가는 PARK-STAGE order 를 낸다. 보내는 곳은 기존 PARK order 와 같다(점유 허가 포함). */
    private void issuePreStageOrders() {
        if (preStage == null) {
            return;
        }
        Map<String, List<String>> paths = new HashMap<>(); // "셀|AGV" → 도킹까지 경로(이번 판단에서만 쓴다)
        List<Send> sends = preStage.decide(clock(), this::leg2ReadyOf, this::dockOccupied,
                cell -> preStageCandidates(cell, paths));
        for (Send s : sends) {
            List<String> path = paths.get(s.cellId() + "|" + s.agvId());
            if (path == null || path.size() < 2) {
                continue;
            }
            String orderId = PRESTAGE_ORDER_PREFIX + s.cellId() + "-" + s.agvId() + "-" + clock().toEpochMilli() + "-"
                    + (++parkSeq);
            if (sendParkOrder(s.agvId(), orderId, path)) {
                preStage.sent(s.cellId(), s.agvId(), orderId, s.travel(), clock());
                preStageReleaseOfCell.remove(s.cellId());
                LOG.info("prestage send agv={} cell={} order={} travelS={} expectedEnd={}", s.agvId(), s.cellId(),
                        orderId, s.travel().toSeconds(), preStage.expectedEnd(s.cellId()).orElse(null));
            }
        }
    }

    /** 그 셀 도킹으로 보낼 수 있는 차체 AGV 와 거리. 복귀와 같은 조건(freeForIdleMove) + 이미 선행 대기가 아님. */
    private List<Candidate> preStageCandidates(String cell, Map<String, List<String>> paths) {
        Optional<String> dock = preStageRoutes.dockOf(cell);
        if (dock.isEmpty()) {
            return List.of();
        }
        List<Candidate> out = new java.util.ArrayList<>();
        for (FleetRegistry.AgvSnapshot s : fleet.snapshots()) {
            String agv = s.agvId();
            if (preStage.typeOf(agv).orElse(null) != AgvType.BODY || preStage.isStaged(agv) || !freeForIdleMove(s)) {
                continue;
            }
            Optional<Route> r = preStageRoutes.find(agv, s.lastNodeId(), dock.get());
            if (r.isEmpty() || r.get().nodePath().size() < 2) {
                continue;
            }
            paths.put(cell + "|" + agv, r.get().nodePath());
            out.add(new Candidate(agv, r.get().lengthM()));
        }
        return out;
    }

    /** 그 차의 leg 2 가 이미 ready 이거나 그 뒤 단계인가. */
    private boolean leg2ReadyOf(String vehicleNo) {
        return board.tasks().stream().anyMatch(t -> t.type() == TaskType.BODY_TRANSFER && t.leg() == 2
                && vehicleNo.equals(t.vehicleNo()) && (t.ready() || t.status() != TaskStatus.PLANNED));
    }

    /** 도킹이 찼다: 어떤 AGV 가 그 도킹 노드에 있거나, AGV 를 잡은 task 의 출발지·도착지가 그 도킹이다. 모르면 찬 것으로 본다. */
    private boolean dockOccupied(String cell) {
        Optional<String> dock = preStageRoutes.dockOf(cell);
        if (dock.isEmpty()) {
            return true;
        }
        String d = dock.get();
        for (FleetRegistry.AgvSnapshot s : fleet.snapshots()) {
            if (d.equals(s.lastNodeId())) {
                return true;
            }
        }
        for (String agv : board.busyAgvs()) {
            Optional<Task> t = board.activeTaskOf(agv);
            if (t.isPresent() && (d.equals(board.pickupNodeOf(t.get()).orElse(null))
                    || d.equals(board.dropoffNodeOf(t.get()).orElse(null)))) {
                return true;
            }
        }
        return false;
    }

    /** Dispatcher 와 같은 규칙: 키트 공급은 부품 AGV, 나머지는 차체 AGV. */
    private static AgvType wantedType(Task t) {
        return t.type() == TaskType.KIT_SUPPLY ? AgvType.PARTS : AgvType.BODY;
    }

    /** 복귀 order 취소 결과. 성공하면 복귀 order 를 지운다(task 가 없으므로 BLOCKED 로 만들 것도 없다). */
    private void parkAfterCancel(Command c) {
        if (c.type() != ActionType.CANCEL_ORDER || !c.status().done()) {
            return;
        }
        if (c.actionId().equals(parkCancels.get(c.agvId()))) {
            parkCancels.remove(c.agvId());
            if (c.status() == Status.SUCCEEDED) {
                String id = parkOrders.remove(c.agvId());
                trafficRelease(c.agvId(), id); // 취소가 확인됐다: 앞길 예약을 놓는다(점유 꺼짐이면 놓을 것 없음)
            }
        }
    }

    private void publishChanges() {
        for (Task t : board.drainPassedThrough()) {
            bus.publish(Topics.FMS_TASK, messages.task(t, currentEta(t), publishedPickupEta(t))); // 건너뛴 중간 단계(최종 단계 앞)
        }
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
            bus.publish(Topics.FMS_TASK, messages.task(t, eta, publishedPickupEta(t)));
        }
    }

    /**
     * 싣고 TO_DROPOFF 로 바뀔 때까지 남은 초. eta_s 와 달리 계산할 수 없으면 null(마지막 값을 유지하지 않는다).
     * ASSIGNED·TO_PICKUP·LOADING 만 값이 있고 BLOCKED·종료·TO_DROPOFF 이후·PLANNED·통신 끊김·일시정지는 null.
     */
    private Integer pickupEta(Task t) {
        if (t.status() != TaskStatus.ASSIGNED && t.status() != TaskStatus.TO_PICKUP
                && t.status() != TaskStatus.LOADING) {
            return null;
        }
        String agv = t.agvId();
        if (agv == null || fleet.snapshot(agv).map(s -> s.link() == Link.LOST).orElse(false)
                || fleet.lastReport(agv).map(AgvReport::paused).orElse(false)) {
            return null;
        }
        if (t.status() == TaskStatus.LOADING) {
            if (t.loadingStartedAt() == null) {
                return null;
            }
            long elapsed = Duration.between(t.loadingStartedAt(), clock()).toSeconds();
            return (int) Math.max(0, RemainingTime.LOADING_S - elapsed);
        }
        RemainingTime rt = remainingByTask.get(t.taskId());
        if (rt == null) {
            return null;
        }
        var eta = rt.pickupAt(t.status(), lastNodeByAgv.get(agv));
        // 위치를 모르거나 경로에 없으면(배정·재배정 직후, 셀 고장 이동처럼 위치 갱신이 뒤처진 경우) 배정 시점 값
        return eta.isPresent() ? Integer.valueOf(eta.getAsInt()) : Integer.valueOf(rt.pickupAtAssignment());
    }

    /** pickupEta 를 계산하고 마지막으로 낸 값으로 기억한다. */
    private Integer publishedPickupEta(Task t) {
        Integer v = pickupEta(t);
        if (v == null) {
            lastPickupEta.remove(t.taskId());
        } else {
            lastPickupEta.put(t.taskId(), v);
        }
        return v;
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
            Integer pickup = pickupEta(t);
            Integer lastPickup = lastPickupEta.get(t.taskId());
            boolean pickupMoved = pickup != null && lastPickup != null
                    && Math.abs(pickup - lastPickup) >= ETA_REPUBLISH_STEP_S;
            if (pickupMoved
                    || (eta != null && (last == null || Math.abs(eta - last) >= ETA_REPUBLISH_STEP_S))) {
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
            SentOrder so = sentOrders.get(agvId);
            if (seq != null && so != null && so.firstSeq() > 0) {
                seq = seq >= so.firstSeq() ? seq - so.firstSeq() : null; // 이어 보낸 order: 경로 위치 = (seq - 첫 sequenceId)/2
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
                sendParkOrder(b, nextParkOrderId(b), path.get());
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
                t.orderUpdateId(), 0));
    }

    /**
     * 취소 뒤 같은 AGV 에서 이어 보내는 order(수동·셀 고장 재배정). 점유를 켰으면 옛 예약·갱신 기록을 지운 뒤 새 경로를 다시
     * 예약해 허가된 앞부분만 확정하고(실제 sequence offset 유지) 나머지는 horizon 으로 둔다. 취소로 옛 취급 액션이 FAILED 가
     * 됐으므로 새 id 의 HARD pick(싣기 전이면)·drop 을 담는다. 꺼져 있으면 지금까지와 같은 order(전 구간 확정, 액션 없음).
     *
     * @param needPick 아직 싣지 않았다(경로가 출발지를 거친다)
     */
    private void publishResume(Assignment a, Task t, int firstSeq, boolean needPick) {
        String agv = a.agvId();
        trafficForget(agv);
        if (traffic == TrafficManager.NONE) {
            bus.publish(Topics.agvOrder(agv), orders.buildResume(agv, t.taskId(), a.nodePath(), t.orderUpdateId(), firstSeq));
            return;
        }
        Grant g = traffic.request(agv, t.taskId(), a.nodePath());
        if (g.grantedCount() < 1) {
            board.block(agv, ROUTE_BLOCKED); // 위치를 믿을 수 없다: order 를 보내지 않는다(사람이 확인)
            return;
        }
        List<VdaOrderBuilder.NodeAction> acts = OrderActions.forResume(t.type(), t.taskId(), t.vehicleNo(),
                a.nodePath().size(), needPick ? a.pickupIndex() : -1, t.orderUpdateId());
        bus.publish(Topics.agvOrder(agv), orders.buildResume(agv, t.taskId(), a.nodePath(), t.orderUpdateId(), firstSeq,
                g.grantedCount(), acts));
        sentOrders.put(agv, new SentOrder(t.taskId(), List.copyOf(a.nodePath()), acts, g.grantedCount(), false,
                t.orderUpdateId(), firstSeq));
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
                    s.releasedCount() - 1, gr.grantedCount(), s.actions(), s.firstSeq()));
            sentOrders.put(gr.agvId(), new SentOrder(s.taskId(), s.path(), s.actions(), gr.grantedCount(), s.charge(),
                    updateId, s.firstSeq()));
            fleet.restartStallTimer(gr.agvId()); // 진행 없음은 update order 를 보낸 때부터 잰다(기다린 시간을 세지 않게)
        }
    }

    /**
     * task 가 끝났거나 취소되어 AGV 의 앞길 점유를 놓는다(서 있는 노드의 점유는 남는다). 그 AGV 가 이미 다른 task 의
     * order 를 받았으면(같은 라운드에 새로 배정) 새 점유를 지우지 않도록 task 가 같을 때만 놓는다.
     */
    /**
     * 취소 뒤 이어 보내는 order(수동·셀 고장 재배정)는 점유의 horizon 제어 밖이다(전 구간 확정으로 나간다). 옛 경로의 예약과
     * 갱신 기록을 지워, 옛 경로의 suffix 갱신이 새 order 위에 나가지 않게 한다(서 있는 노드의 점유는 남는다).
     */
    private void trafficForget(String agvId) {
        if (traffic == TrafficManager.NONE) {
            return;
        }
        sentOrders.remove(agvId);
        applyGrants(traffic.release(agvId));
    }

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
                trafficResume(w.agvId(), had);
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
                trafficResume(e.getKey(), e.getValue());
                it.remove();
            }
        }
    }

    /** 점유 대기로 막았던 task 를 원래 단계로 되돌리고, 진행 없음을 지금부터 다시 잰다(기다린 시간을 세지 않게). */
    private void trafficResume(String agvId, String cause) {
        board.resume(agvId, cause);
        fleet.restartStallTimer(agvId);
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
