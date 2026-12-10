package com.sfaas3.team3.tracking.service;

import com.sfaas3.team3.tracking.domain.AgvStatus;
import com.sfaas3.team3.tracking.domain.EquipEventEntry;
import com.sfaas3.team3.tracking.domain.EquipValues;
import com.sfaas3.team3.tracking.domain.EquipmentEvent;
import com.sfaas3.team3.tracking.domain.EquipmentState;
import com.sfaas3.team3.tracking.domain.FmsTask;
import com.sfaas3.team3.tracking.domain.KitEvent;
import com.sfaas3.team3.tracking.domain.KitStock;
import com.sfaas3.team3.tracking.domain.LineState;
import com.sfaas3.team3.tracking.domain.MasterData;
import com.sfaas3.team3.tracking.domain.ProductionSummary;
import com.sfaas3.team3.tracking.domain.StateDurations;
import com.sfaas3.team3.tracking.domain.TaskAssignment;
import com.sfaas3.team3.tracking.domain.Vehicle;
import com.sfaas3.team3.tracking.dto.AgvStateMessage;
import com.sfaas3.team3.tracking.dto.EquipDataMessage;
import com.sfaas3.team3.tracking.dto.EquipEventMessage;
import com.sfaas3.team3.tracking.dto.EquipStatusMessage;
import com.sfaas3.team3.tracking.dto.FmsAssignmentMessage;
import com.sfaas3.team3.tracking.dto.FmsTaskMessage;
import com.sfaas3.team3.tracking.dto.IncomingMessage;
import com.sfaas3.team3.tracking.dto.LineStatusMessage;
import com.sfaas3.team3.tracking.dto.MessageParser;
import com.sfaas3.team3.tracking.dto.RejectReason;
import com.sfaas3.team3.tracking.dto.RejectedMessageException;
import com.sfaas3.team3.tracking.dto.VehicleEventMessage;
import com.sfaas3.team3.tracking.domain.WorkOrderEvent;
import com.sfaas3.team3.tracking.repository.InMemoryCurrentStateStore;
import com.sfaas3.team3.tracking.repository.InMemoryDuplicateFilter;
import com.sfaas3.team3.tracking.repository.TrackingRepository;
import com.sfaas3.team3.tracking.repository.TaskSnapshot;
import com.sfaas3.team3.tracking.repository.TrackingSnapshot;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 수집·실적(M8)의 입구. MQTT 메시지 하나를 받아 검사하고 상태에 반영한 뒤, 바로 저장하고 바깥에 알린다.
 * MessageSubscriber가 이 handle()을 부른다 (TrackingRunner).
 *
 * 처리 순서: 파싱 → 검사 → 시계 차이 기록 → 미래 시각 → 중복 → 반영.
 * 중복 확인을 검사 뒤에 두어, 거부된 메시지의 msg_id는 기억하지 않는다.
 */
public class TrackingService {

    private static final Logger log = LoggerFactory.getLogger(TrackingService.class);
    /** 미래 시각 허용 오차. 이보다 더 미래인 ts는 거부한다 (decision D-009) */
    static final Duration MAX_FUTURE = Duration.ofSeconds(5);
    /** 차량 이벤트는 보낸 설비 ID가 없으므로 토픽 하나를 보낸 곳으로 본다 */
    public static final String VEHICLE_EVENT_SOURCE = "vehicle-event";
    /** fms/task·fms/assignment는 FMS 한 곳이 보낸다 (계약 2장 "발행자는 토픽마다 하나") */
    public static final String FMS_SOURCE = "fms";
    /**
     * 중복 확인용으로 키를 기억하는 시간. QoS 1 재전송은 보통 몇 초 안에 온다.
     * 차량 이벤트는 이 시간이 지나도 DB의 msg_id UNIQUE가 한 번 더 막는다 (decision D-049).
     */
    public static final Duration DUPLICATE_TTL = Duration.ofMinutes(10);

    /**
     * 지금 쓰는 기준정보와 그것으로 만든 검사기·통신 끊김 시간. 기준정보 반영(T3-24) 때 reloadMasterData가 통째로 바꾼다.
     * 통신 끊김 시간은 운영 기준 값이라 코드에 숫자를 두지 않는다 (decision D-032)
     */
    private volatile Active active;
    private final Clock clock;
    private final MessageParser parser = new MessageParser();
    private final DuplicateFilter duplicates;
    private final VehicleTracker vehicles;
    private final EquipmentTracker equipments;
    private final EquipReportTracker equipReports;
    private final LineTracker lines;
    private final AgvTracker agvs;
    private final TaskTracker tasks;
    private final KitStockTracker kitStocks = new KitStockTracker();
    // 거부 이유별 개수. 거부된 메시지는 표에 저장하지 않고 로그와 개수로만 남긴다 (decision D-010)
    private final Map<RejectReason, AtomicLong> rejected = new ConcurrentHashMap<>();
    // nodeStates·edgeStates가 없는 AGV state. 거부하지 않고 "작업 여부 모름"으로 받되, 거부처럼 개수와 로그로 남긴다 (D-065)
    private final AtomicLong missingNodeStates = new AtomicLong();
    private final Set<String> missingNodeStatesLogged = ConcurrentHashMap.newKeySet();
    // 보낸 곳별 최근 시계 차이(수신 시각 − ts). 어느 PC 시계가 틀렸는지 찾는 데 쓴다 (decision D-013)
    private final Map<String, Duration> clockSkews = new ConcurrentHashMap<>();
    // 상태 지연(수신 시각 − ts) 히스토그램 (#6 PR4-b). 요약 로그 스레드가 읽는다. 안은 LongAdder 라 잠금 없이 같이 써도 된다
    private final LatencyHistogram stateLatency = new LatencyHistogram();
    // 기준정보 미등록 동안 모르는 ID 거부는 요약만 남긴다 (T3-VVV). handle·reloadMasterData(synchronized) 안에서만 쓴다
    private final UnregisteredRejectLog unregisteredRejects = new UnregisteredRejectLog(log);

    private final TrackingRepository repository;
    private final List<TrackingListener> listeners;
    // 상태 저장 방식과 바뀜 표시 (#1 계획 PR2, D31·D36). 실행 중에는 바꾸지 않는다
    private final StateWriteMode stateWriteMode;
    private final StateChangeBuffer stateChanges;

    /** 저장·알림 없이 메모리만 쓴다 (단위 테스트용) */
    public TrackingService(MasterData masterData, Clock clock) {
        this(masterData, clock, TrackingRepository.NONE, List.of());
    }

    /** 현재 상태와 중복 기억은 서버 메모리에 둔다 (서버 한 대) */
    public TrackingService(MasterData masterData, Clock clock, TrackingRepository repository,
                           List<TrackingListener> listeners) {
        this(masterData, clock, repository, listeners, new InMemoryCurrentStateStore(),
                new InMemoryDuplicateFilter(clock));
    }

    /**
     * @param store      현재 상태 저장소. 메모리 또는 (여러 대일 때) Redis (decision D-049)
     * @param duplicates 중복 확인. 메모리 또는 (여러 대일 때) Redis
     */
    public TrackingService(MasterData masterData, Clock clock, TrackingRepository repository,
                           List<TrackingListener> listeners, CurrentStateStore store, DuplicateFilter duplicates) {
        this(masterData, clock, repository, listeners, store, duplicates, StateWriteMode.IMMEDIATE,
                new StateChangeBuffer());
    }

    /** 상태 저장 방식을 고른다 (#1 계획 PR2, D36). 현재 상태·중복 기억은 메모리 */
    public TrackingService(MasterData masterData, Clock clock, TrackingRepository repository,
                           List<TrackingListener> listeners, StateWriteMode stateWriteMode,
                           StateChangeBuffer stateChanges) {
        this(masterData, clock, repository, listeners, new InMemoryCurrentStateStore(),
                new InMemoryDuplicateFilter(clock), stateWriteMode, stateChanges);
    }

    /**
     * @param stateWriteMode IMMEDIATE 면 상태를 메시지마다 바로 저장, BATCH 면 바뀜만 표시한다 (D36)
     * @param stateChanges   BATCH 에서 바뀜 표시와 이력을 담는 곳 (D31)
     */
    public TrackingService(MasterData masterData, Clock clock, TrackingRepository repository,
                           List<TrackingListener> listeners, CurrentStateStore store, DuplicateFilter duplicates,
                           StateWriteMode stateWriteMode, StateChangeBuffer stateChanges) {
        this.stateWriteMode = stateWriteMode;
        this.stateChanges = stateChanges;
        this.active = new Active(masterData);
        this.clock = clock;
        this.duplicates = duplicates;
        this.vehicles = new VehicleTracker(masterData, store);
        this.equipments = new EquipmentTracker(store);
        this.equipReports = new EquipReportTracker(store);
        this.lines = new LineTracker(store);
        this.agvs = new AgvTracker(store);
        this.tasks = new TaskTracker(store);
        this.repository = repository;
        this.listeners = List.copyOf(listeners);
        kitStocks.load(masterData, clock.instant()); // 이벤트를 받기 전 updated_at = 초기 적재 시각 (T3-64)
    }

    /**
     * synchronized: 메시지 하나의 처리(중복 기억 + 여러 상태 갱신)가 다른 처리와 섞이지 않게 한다.
     * Transactional: 메시지 하나가 여러 표(work_order, work_order_step, work_order_event)를 바꾸므로 한 묶음으로 저장한다.
     */
    @Transactional
    public synchronized HandleResult handle(String topic, String payload) {
        return process(topic, payload);
    }

    /**
     * batch 모드의 상태 메시지 입구 (#1 계획 PR2, D33). 설비 status·data, 라인 status, AGV state 만 받는다.
     * 트랜잭션이 없다: 상태 분기가 DB 대신 바뀜만 표시하므로, 메시지마다 커넥션을 빌리지 않고 DB가 멈춰도 처리가 돈다.
     * 사건은 여러 표를 한 묶음으로 써야 하므로 handle(@Transactional)로 보낸다.
     */
    public synchronized HandleResult handleState(String topic, String payload) {
        requireBatch("handleState");
        if (IngestStats.kindOf(topic) != IngestStats.Kind.STATE) {
            throw new IllegalArgumentException("handleState 는 상태 토픽만 받는다: " + topic);
        }
        return process(topic, payload);
    }

    /** handle·handleState 의 공통 처리. 트랜잭션은 부른 입구가 정한다(handle 만 @Transactional) */
    private HandleResult process(String topic, String payload) {
        IncomingMessage message = null; // 거부 WARN 의 msg_key 용. 파싱 전에 거부되면 null(→ unknown)
        try {
            message = parser.parse(topic, payload);
            Instant ts = active.validator().validate(message);
            Instant receivedAt = clock.instant();
            clockSkews.put(sourceOf(message), Duration.between(ts, receivedAt)); // 미래 시각 거부 전에 기록
            rejectIfFuture(ts, receivedAt);
            if (!duplicates.firstTime(dedupKey(message), DUPLICATE_TTL)) {
                return HandleResult.duplicate(); // 이미 반영한 메시지: 상태를 건드리지 않는다
            }
            if (!apply(message, ts, receivedAt)) {
                return HandleResult.stale(); // 옛 revision의 task 등: 상태를 되돌리지 않는다 (T3-26)
            }
            recordStateLatency(message, ts, receivedAt); // #6: 반영 뒤, 커밋 전(커밋은 프록시가 이 메서드 밖에서)
            return HandleResult.accepted();
        } catch (RejectedMessageException e) {
            rejected.computeIfAbsent(e.reason(), r -> new AtomicLong()).incrementAndGet();
            if (e.reason() == RejectReason.UNKNOWN_ID && active.masterData().isEmpty()) {
                unregisteredRejects.rejected(topic, clock.instant()); // 미등록: 모든 메시지가 여기로 온다. 요약만
            } else {
                log.warn("메시지 거부 topic={} {} msg_key={}", topic, e.getMessage(), logKey(message)); // #5: 키만 덧붙임
            }
            return HandleResult.rejected(e.reason());
        }
    }

    /**
     * 상태 지연 기록 (#6 PR4-b, D20): 설비 status·라인 status·AGV state 만. 설비 data(DB에 안 씀)와 사건은 넣지 않는다.
     * apply 뒤에 부르므로 저장 SQL 이 실패한 메시지(apply 안에서 예외)는 들어가지 않는다. 커밋 단계 실패는 들어간다.
     */
    private void recordStateLatency(IncomingMessage message, Instant ts, Instant receivedAt) {
        if (message instanceof EquipStatusMessage || message instanceof LineStatusMessage
                || message instanceof AgvStateMessage) {
            stateLatency.record(Duration.between(ts, receivedAt)); // 음수 = 0~5초 미래 ts (D22)
        }
    }

    /** 정확히 5초는 받는다. 5초를 "넘으면" 거부 */
    private static void rejectIfFuture(Instant ts, Instant receivedAt) {
        if (ts.isAfter(receivedAt.plus(MAX_FUTURE))) {
            throw new RejectedMessageException(RejectReason.FUTURE_TS,
                    "ts=" + ts + " 수신=" + receivedAt + " (허용 " + MAX_FUTURE.toSeconds() + "초)");
        }
    }

    /**
     * 통신 끊김 판정. 마지막으로 받은 지 판정 시간(운영 기준) 이상 지난 설비·라인·AGV를 끊김으로 바꾼다.
     * 3단계에서 1초마다 부른다.
     */
    @Transactional
    public synchronized void checkCommLost() {
        Instant now = clock.instant();
        Instant silentSince = now.minus(active.commLostAfter());
        for (EquipmentEvent event : equipments.checkCommLost(silentSince, now, active.masterData().nonMonitoredEquipIds())) {
            repository.saveEquipment(equipments.find(event.equipId()).orElseThrow(), event);
            notifyChange(TrackingChange.Kind.EQUIPMENT, event.equipId());
        }
        for (LineState line : lines.checkCommLost(silentSince)) {
            repository.saveLine(line);
            notifyChange(TrackingChange.Kind.LINE, line.zoneId());
        }
        for (AgvStatus agv : agvs.checkCommLost(silentSince)) {
            repository.saveAgv(agv);
            notifyChange(TrackingChange.Kind.AGV, agv.agvId());
        }
    }

    /**
     * batch 모드의 통신 끊김 판정 (#1 계획 PR2, D33). 판정은 checkCommLost 와 같고, DB 대신 바뀜만 표시한다.
     * 트랜잭션이 없다. 1초마다 부른다(Runner 연결은 2-d).
     */
    public synchronized void markCommLost() {
        requireBatch("markCommLost");
        Instant now = clock.instant();
        Instant silentSince = now.minus(active.commLostAfter());
        for (EquipmentEvent event : equipments.checkCommLost(silentSince, now, active.masterData().nonMonitoredEquipIds())) {
            persistEquipment(event.equipId(), event);
            notifyChange(TrackingChange.Kind.EQUIPMENT, event.equipId());
        }
        for (LineState line : lines.checkCommLost(silentSince)) {
            persistLine(line.zoneId());
            notifyChange(TrackingChange.Kind.LINE, line.zoneId());
        }
        for (AgvStatus agv : agvs.checkCommLost(silentSince)) {
            persistAgv(agv.agvId());
            notifyChange(TrackingChange.Kind.AGV, agv.agvId());
        }
    }

    /**
     * 바뀜 표시를 꺼낸다 (D31). 저장 스레드(2-c)가 1초마다 부른다. 메모리만 읽어 짧다.
     * 같은 잠금이라 처리 중인 handleState 가 끝난 뒤에 꺼낸다. DB 쓰기는 이 잠금 밖에서 한다.
     * immediate 모드에서는 표시가 없으므로 늘 빈 묶음이다.
     */
    public synchronized StateBatch drainStateChanges() {
        return stateChanges.drain(equipments::find, lines::find, agvs::find);
    }

    /** 저장에 실패한 묶음을 되돌린다 (D35). 처음 표시 시각은 그대로, 값은 다음 꺼내기 때 메모리의 최신 값 */
    public synchronized void requeueStateChanges(StateBatch batch) {
        stateChanges.requeue(batch);
    }

    /** 이력 큐 상한을 넘어 버린 이력 수(누적, D7) */
    public long stateEventsDropped() {
        return stateChanges.eventsDropped();
    }

    /** 아직 저장하지 않은 바뀜 표시 수(지금 값). 잠금 없이 읽는다(ConcurrentHashMap 크기) */
    public int pendingStateKeys() {
        return stateChanges.pendingKeys();
    }

    /** 아직 저장하지 않은 이력 수(지금 값) */
    public int pendingStateEvents() {
        return stateChanges.pendingEvents();
    }

    /** 이 서비스가 상태를 쓰는 방식. Runner 가 입구(handle / handleState)를 고를 때 본다 (D33) */
    public StateWriteMode stateWriteMode() {
        return stateWriteMode;
    }

    private void requireBatch(String entry) {
        if (stateWriteMode != StateWriteMode.BATCH) {
            throw new IllegalStateException(entry + " 는 batch 모드에서만 부른다. 지금 모드: " + stateWriteMode);
        }
    }

    /*
     * 상태 분기의 "바로 저장 / 표시" (#1 계획 PR2). 모드에 따라 둘 중 하나만 한다.
     * 부르기 전에 tracker 가 메모리에 반영해 두었다: 순서는 메모리 → 표시 → 이력 (D31).
     */

    /** @param event 상태가 바뀌었을 때의 이력. 같은 상태면 null */
    private void persistEquipment(String equipId, EquipmentEvent event) {
        if (stateWriteMode == StateWriteMode.BATCH) {
            stateChanges.markEquipment(equipId, clock.instant());
            if (event != null) {
                stateChanges.addEvent(event);
            }
        } else {
            repository.saveEquipment(equipments.find(equipId).orElseThrow(), event);
        }
    }

    private void persistLine(String zoneId) {
        if (stateWriteMode == StateWriteMode.BATCH) {
            stateChanges.markLine(zoneId, clock.instant());
        } else {
            repository.saveLine(lines.find(zoneId).orElseThrow());
        }
    }

    private void persistAgv(String agvId) {
        if (stateWriteMode == StateWriteMode.BATCH) {
            stateChanges.markAgv(agvId, clock.instant());
        } else {
            repository.saveAgv(agvs.find(agvId).orElseThrow());
        }
    }

    /**
     * 재시작 복구 (통합 I3, decision D-043). DB의 마지막 상태로 메모리 상태를 채운다. 구독을 시작하기 전에 부른다.
     * - 설비·라인·AGV: 상태 표를 그대로 넣는다.
     * - 차량: work_order_event를 받은 순서대로 다시 적용한다. 받은 msg_id는 중복 기억에도 넣는다.
     * 복구는 이 메서드 안에서 tracker만 직접 부른다. 저장(repository.save*)과 알림(listeners)을 거치지 않으므로
     * 복구 중에는 바깥으로 아무것도 나가지 않는다. "복구 중" 플래그를 두지 않고 길을 나눈 것이다 (decision D-044).
     */
    @Transactional(readOnly = true)
    public synchronized void restore() {
        TrackingSnapshot snapshot = repository.loadAll();
        Instant restoredAt = clock.instant();
        equipments.restore(snapshot.equipments(), snapshot.equipmentEvents(), restoredAt);
        // 설비 이벤트: 설비별 최근 20개. 받은 msg_id는 중복 기억에도 넣는다 (T3-47). values는 DB에 없다
        List<EquipEventEntry> equipEvents = repository.loadRecentEquipEvents(EquipReportTracker.RECENT_EVENTS);
        equipReports.restore(equipEvents);
        equipEvents.forEach(e -> duplicates.firstTime(e.msgId(), DUPLICATE_TTL));
        // 셀 키트 재고: 설비별 최근 20개와 따로, 설비·키트별 최신 키트 이벤트를 읽어 셀로 합친다 (T3-64)
        List<KitEvent> kitEvents = repository.loadLatestKitEvents();
        kitStocks.restore(kitEvents, active.masterData());
        lines.restore(snapshot.lines(), restoredAt);
        agvs.restore(snapshot.agvs(), restoredAt);
        for (WorkOrderEvent event : snapshot.vehicleEvents()) {
            vehicles.apply(toMessage(event), event.ts());
            duplicates.firstTime(event.msgId(), DUPLICATE_TTL);
        }
        // task: 진행 중 + 보관 시간 안에 끝난 것. 다시 온 옛 task 메시지는 revision 비교가 막는다
        TaskSnapshot taskSnapshot = repository.loadTasks(restoredAt.minus(TaskTracker.FINISHED_RETENTION));
        tasks.restore(taskSnapshot);
        taskSnapshot.assignments().forEach(a -> duplicates.firstTime(a.msgId(), DUPLICATE_TTL));
        log.info("M8 복구: 설비 {}, 설비 이벤트 {}, 키트 이벤트 {}, 라인 {}, AGV {}, 차량 이벤트 {}, task {}",
                snapshot.equipments().size(), equipEvents.size(), kitEvents.size(), snapshot.lines().size(),
                snapshot.agvs().size(), snapshot.vehicleEvents().size(), taskSnapshot.tasks().size());
    }

    /**
     * 보관 시간(30분)이 지난 끝난 task를 메모리에서 뺀다. DB에는 남는다. 화면에 따로 알리지 않는다 (decision D-067).
     * TrackingRunner가 1초마다 부른다.
     */
    public synchronized void evictFinishedTasks() {
        int removed = tasks.evict(clock.instant());
        if (removed > 0) {
            log.debug("끝난 task {}건을 메모리에서 뺐다", removed);
        }
    }

    /**
     * 메모리에 반영하고, 바뀐 상태를 바로 저장한 뒤 바깥에 알린다 (건별 저장, decision D-041).
     * 상태 3종(설비 status, 라인 status, AGV state)은 batch 모드면 저장 대신 바뀜만 표시한다 (#1 계획 PR2).
     *
     * @return 반영했으면 true. 옛 revision의 task처럼 반영하지 않았으면 false
     */
    private boolean apply(IncomingMessage message, Instant ts, Instant receivedAt) {
        switch (message) {
            case EquipStatusMessage m -> {
                EquipmentEvent event = equipments.apply(m, ts, receivedAt);
                persistEquipment(m.equipId(), event); // immediate: 바로 저장, batch: 표시 (#1 PR2)
                notifyChange(TrackingChange.Kind.EQUIPMENT, m.equipId());
            }
            case EquipEventMessage m -> {
                // 상태는 바꾸지 않는다(status로만). 기록만 하고 설비 1대 전체를 다시 보낸다 (T3-47, 11/17 결정)
                EquipEventEntry entry = equipReports.applyEvent(m, ts, receivedAt);
                OptionalLong storedId = repository.saveEquipEvent(entry);
                notifyChange(TrackingChange.Kind.EQUIPMENT, m.equipId());
                if (storedId.isPresent() && KitStockTracker.isKitEvent(m.eventType())) {
                    applyKitStockAfterCommit(m, ts, storedId.getAsLong());
                }
            }
            case EquipDataMessage m ->
                // 저장·알림 없음: 1초마다 오는 status가 /topic/equipments로 나갈 때 최신 values가 같이 실린다
                equipReports.applyData(m, ts, receivedAt);
            case LineStatusMessage m -> {
                lines.apply(m, ts, receivedAt);
                persistLine(m.zoneId());
                notifyChange(TrackingChange.Kind.LINE, m.zoneId());
            }
            case VehicleEventMessage m -> {
                Vehicle vehicle = vehicles.apply(m, ts);
                repository.saveVehicle(vehicle, toEvent(m, vehicle, ts, receivedAt));
                notifyChange(TrackingChange.Kind.VEHICLE, m.bodyNo());
            }
            case AgvStateMessage m -> {
                countMissingNodeStates(m);
                agvs.apply(m, ts, receivedAt);
                persistAgv(m.serialNumber());
                notifyChange(TrackingChange.Kind.AGV, m.serialNumber());
            }
            case FmsTaskMessage m -> {
                Optional<FmsTask> previous = tasks.find(m.taskId());
                String prevStatus = previous.map(FmsTask::status).orElse(null);
                Optional<FmsTask> applied = tasks.apply(m, ts, receivedAt);
                if (applied.isEmpty()) {
                    return false;
                }
                repository.saveTask(applied.get(), m.msgId(), prevStatus);
                notifyChange(TrackingChange.Kind.TASK, m.taskId());
                Set<TrackingChange> stocks = new LinkedHashSet<>();
                previous.flatMap(this::supplyStockChange).ifPresent(stocks::add);
                supplyStockChange(applied.get()).ifPresent(stocks::add);
                stocks.forEach(this::notifyChange);
            }
            case FmsAssignmentMessage m -> {
                Optional<TaskAssignment> applied = tasks.applyAssignment(m, ts, receivedAt);
                if (applied.isEmpty()) {
                    return false;
                }
                repository.saveAssignment(applied.get()); // task보다 먼저 와도 저장한다
                if (tasks.find(m.taskId()).isPresent()) {
                    notifyChange(TrackingChange.Kind.TASK, m.taskId()); // task가 없으면 화면에 보낼 것이 없다
                }
            }
        }
        return true;
    }

    /**
     * 셀 키트 재고 (T3-64). 새로 저장된 키트 이벤트만(같은 msg_id가 이미 있으면 storedId가 없다) 커밋된 뒤 현재값에
     * 반영하고, 현재값이 바뀌었을 때만 알린다. 롤백되면 반영하지 않는다. 트랜잭션이 없으면(메모리 전용) 바로 반영한다.
     * 셀은 검사에서 확인한 설비 → 구역 매핑이다.
     */
    private void applyKitStockAfterCommit(EquipEventMessage m, Instant ts, long storedId) {
        String zoneId = active.masterData().zoneOf(m.equipId()).orElseThrow();
        KitEvent event = new KitEvent(storedId, m.msgId(), m.equipId(), m.kitCode(), m.stock(), ts);
        Runnable apply = () -> {
            if (kitStocks.apply(zoneId, event)) {
                notifyChange(TrackingChange.kitStock(zoneId, m.kitCode()));
            }
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    apply.run();
                }
            });
        } else {
            apply.run();
        }
    }

    /** 1초마다 오므로 AGV마다 처음 한 번만 경고 로그를 남기고, 나머지는 개수만 센다 */
    private void countMissingNodeStates(AgvStateMessage m) {
        if (m.nodeStates() != null && m.edgeStates() != null) {
            return;
        }
        long total = missingNodeStates.incrementAndGet();
        if (missingNodeStatesLogged.add(m.serialNumber())) {
            log.warn("AGV state에 nodeStates·edgeStates 없음 agv={} (받되 작업 여부 모름으로 둔다, 계약 3.9) 누적 {}건",
                    m.serialNumber(), total);
        }
    }

    /** 알림이 실패해도(예: 화면 연결 끊김) 저장과 다음 메시지 처리는 계속한다 */
    private void notifyChange(TrackingChange.Kind kind, String id) {
        notifyChange(new TrackingChange(kind, id));
    }

    private void notifyChange(TrackingChange change) {
        for (TrackingListener listener : listeners) {
            try {
                listener.onChange(change);
            } catch (RuntimeException e) {
                log.warn("상태 알림 실패 {}", change, e);
            }
        }
    }

    /** 받은 차량 메시지 → work_order_event 1행. 회차는 반영한 뒤의 그 공정 최근 회차 */
    private static WorkOrderEvent toEvent(VehicleEventMessage m, Vehicle vehicle, Instant ts, Instant receivedAt) {
        if (WorkOrderEvent.BODY_REGISTERED.equals(m.eventType())) {
            return WorkOrderEvent.registered(m.msgId(), m.bodyNo(), m.spec(), m.planId(), m.planSeq(), ts, receivedAt);
        }
        int round = vehicle.latestStep(m.stepId()).orElseThrow().round();
        return WorkOrderEvent.step(m.msgId(), m.bodyNo(), m.stepId(), m.phase(), round, m.result(), m.ngCode(),
                ts, receivedAt);
    }

    /** work_order_event 1행 → 받은 메시지 모양. 복구 때 VehicleTracker에 다시 넣는다 */
    private static VehicleEventMessage toMessage(WorkOrderEvent e) {
        return new VehicleEventMessage(e.msgId(), e.ts().toString(), e.eventType(), e.bodyNo(),
                e.spec(), e.planId(), e.planSeq(), e.stepId(), e.phase(), e.result(), e.ngCode());
    }

    public ProductionSummary production() {
        return vehicles.summary();
    }

    /** 검사·판정에 쓰는 기준정보. 조회 API가 기준정보 전체 목록을 만들 때 쓴다 */
    public MasterData masterData() {
        return active.masterData();
    }

    /**
     * 기준정보 반영(T3-24) 뒤 새 기준정보로 바꾼다. 메시지 처리(handle)·통신 끊김 판정과 같은 잠금이라 처리 하나는
     * 옛 것이나 새 것 하나만 본다. 다음 메시지부터 새 기준정보로 검사·반영한다(새 설비·AGV·사양을 받는다).
     * 현재 상태(차량·설비·AGV·task)는 그대로 둔다: 기준정보에서 빠진 ID의 상태도 지우지 않는다(조회 목록에서만 빠진다).
     */
    public synchronized void reloadMasterData(MasterData next) {
        Set<String> previousExcluded = active.masterData().nonMonitoredEquipIds();
        kitStocks.load(next, clock.instant());
        this.active = new Active(next);
        vehicles.useMasterData(next);
        if (!next.isEmpty()) {
            unregisteredRejects.registered(); // 미등록 → 등록: 남은 요약 건수를 남기고 다시 거부마다 WARN
        }
        Set<String> changed = new LinkedHashSet<>(previousExcluded);
        changed.addAll(next.nonMonitoredEquipIds());
        for (String id : changed) {
            if (next.equipIds().contains(id) && previousExcluded.contains(id) != next.nonMonitoredEquipIds().contains(id)) {
                notifyChange(TrackingChange.Kind.EQUIPMENT, id);
            }
        }
    }

    /** 기준정보 하나와 그것으로 만든 것들. 함께 바뀌어야 하므로 한 객체로 묶는다 */
    private record Active(MasterData masterData, Duration commLostAfter, MessageValidator validator) {
        Active(MasterData masterData) {
            this(masterData, masterData.commLostAfter(), new MessageValidator(masterData));
        }
    }

    /** 받은 차량 전부 (순서 없음) */
    public List<Vehicle> vehicles() {
        return vehicles.all();
    }

    public Optional<Vehicle> vehicle(String bodyNo) {
        return vehicles.find(bodyNo);
    }

    public Optional<EquipmentState> equipment(String equipId) {
        return equipments.find(equipId);
    }

    public Optional<AgvStatus> agv(String agvId) {
        return agvs.find(agvId);
    }

    public Optional<LineState> line(String zoneId) {
        return lines.find(zoneId);
    }

    /** 상태별 누적 시간과 가동률. 지금 진행 중인 상태 시간도 포함한다. */
    public Optional<StateDurations> equipmentDurations(String equipId) {
        return equipments.durations(equipId, clock.instant());
    }

    /** 설비 상태가 바뀐 기록. 오래된 것부터, 최근 20개 */
    public List<EquipmentEvent> equipmentHistory(String equipId) {
        return equipments.history(equipId);
    }

    /** 설비가 보낸 이벤트. ts 순서로 오래된 것부터, 최근 20개 (T3-47) */
    public List<EquipEventEntry> equipEvents(String equipId) {
        return equipReports.events(equipId);
    }

    /** 설비의 마지막 값. 받은 적 없거나 재시작 뒤 아직 안 왔으면 비어 있다 (T3-47) */
    public Optional<EquipValues> equipValues(String equipId) {
        return equipReports.values(equipId);
    }

    /** 셀 키트 재고. 지금 기준정보의 재고 기준 조합 전부, 셀·키트 순 (T3-64) */
    public synchronized List<KitStock> kitStocks() {
        MasterData masterData = active.masterData();
        List<FmsTask> currentTasks = tasks.all();
        return kitStocks.all(masterData).stream().map(s -> withInbound(s, currentTasks, masterData)).toList();
    }

    /** 셀 키트 재고 하나. 재고 기준에 없는 조합이면 비어 있다 (T3-64) */
    public synchronized Optional<KitStock> kitStock(String zoneId, String kitCode) {
        MasterData masterData = active.masterData();
        return kitStocks.find(masterData, zoneId, kitCode).map(s -> withInbound(s, tasks.all(), masterData));
    }

    /**
     * 정지 권고(M9)용 셀 키트 재고: 키트 이벤트를 받은(또는 복원한) 셀·키트만 값을 준다 (T3-93).
     * 이벤트 전 init_stock은 받은 값이 아니라 결품 판단에 쓰지 않는다(init_stock이 0인 조합도 결품이 아니다).
     */
    public synchronized Optional<KitStock> reportedKitStock(String zoneId, String kitCode) {
        MasterData masterData = active.masterData();
        return kitStocks.findReported(masterData, zoneId, kitCode).map(s -> withInbound(s, tasks.all(), masterData));
    }

    private static KitStock withInbound(KitStock stock, List<FmsTask> currentTasks, MasterData masterData) {
        int inbound = currentTasks.stream()
                .filter(t -> "KIT_SUPPLY".equals(t.type()) && !t.finished())
                .filter(t -> stock.kitCode().equals(t.kitCode()) && t.qty() != null)
                .filter(t -> masterData.stationZoneOf(t.toStation()).filter(stock.zoneId()::equals).isPresent())
                .mapToInt(FmsTask::qty).sum();
        return new KitStock(stock.zoneId(), stock.kitCode(), stock.qty(), stock.maxQty(), stock.reorderPoint(),
                inbound, stock.updatedAt());
    }

    /** 대상이 바뀌는 revision은 이전 셀·키트의 운반 중 수량도 갱신한다. */
    private Optional<TrackingChange> supplyStockChange(FmsTask task) {
        if (!"KIT_SUPPLY".equals(task.type()) || task.kitCode() == null) {
            return Optional.empty();
        }
        MasterData masterData = active.masterData();
        return masterData.stationZoneOf(task.toStation())
                .filter(zone -> masterData.kitPolicy(zone, task.kitCode()).isPresent())
                .map(zone -> TrackingChange.kitStock(zone, task.kitCode()));
    }

    /** 메모리에 있는 FMS task 전부 (순서 없음) */
    public List<FmsTask> tasks() {
        return tasks.all();
    }

    public Optional<FmsTask> task(String taskId) {
        return tasks.find(taskId);
    }

    /** task의 마지막 배정. task보다 먼저 온 배정도 있다 */
    public Optional<TaskAssignment> taskAssignment(String taskId) {
        return tasks.assignment(taskId);
    }

    /** 보낸 곳의 최근 시계 차이(수신 시각 − ts). 양수 = 늦게 도착, 음수 = 보낸 PC 시계가 빠름 */
    public Optional<Duration> clockSkew(String sourceId) {
        return Optional.ofNullable(clockSkews.get(sourceId));
    }

    public long rejectedCount(RejectReason reason) {
        AtomicLong count = rejected.get(reason);
        return count == null ? 0 : count.get();
    }

    /** nodeStates·edgeStates가 없어 "작업 여부 모름"으로 받은 AGV state 수 (D-065) */
    public long missingNodeStatesCount() {
        return missingNodeStates.get();
    }

    /** 상태 지연 히스토그램(#6). 요약 로그(IngestStats)가 읽는다 */
    public LatencyHistogram stateLatency() {
        return stateLatency;
    }

    public long rejectedCount() {
        return rejected.values().stream().mapToLong(AtomicLong::get).sum();
    }

    /**
     * 로그에서 메시지 하나를 따라갈 키(#5 PR4-a, 로그 키 msg_key). 값은 중복 판단 키와 같다.
     * 저장 실패 ERROR 처럼 handle 밖에서 키가 필요할 때만 부른다(메시지마다 부르지 않음).
     * 파서는 상태가 없어 잠금 없이 불러도 된다.
     */
    public String msgKeyOf(String topic, String payload) {
        try {
            return logKey(parser.parse(topic, payload));
        } catch (RuntimeException e) { // 파싱할 수 없음
            return UNKNOWN_KEY;
        }
    }

    private static final String UNKNOWN_KEY = "unknown";

    /** 파싱 전(null)이거나 키 필드가 비었으면 unknown */
    private static String logKey(IncomingMessage message) {
        String key = message == null ? null : dedupKey(message);
        return key == null ? UNKNOWN_KEY : key;
    }

    /** 시계 차이를 기록할 보낸 곳: 설비·구역·AGV ID, 차량 이벤트는 토픽 하나 */
    private static String sourceOf(IncomingMessage message) {
        return switch (message) {
            case EquipStatusMessage m -> m.equipId();
            case EquipEventMessage m -> m.equipId();
            case EquipDataMessage m -> m.equipId();
            case LineStatusMessage m -> m.zoneId();
            case VehicleEventMessage m -> VEHICLE_EVENT_SOURCE;
            case AgvStateMessage m -> m.serialNumber();
            case FmsTaskMessage m -> FMS_SOURCE;
            case FmsAssignmentMessage m -> FMS_SOURCE;
        };
    }

    /**
     * 중복 판단 키. OnTrack 메시지는 msg_id.
     * AGV(VDA 5050)는 msg_id가 없어 serialNumber + headerId + timestamp.
     * headerId만 보면 AGV를 다시 켰을 때(0부터 다시 셈) 새 메시지를 중복으로 버린다 (decision D-029).
     */
    private static String dedupKey(IncomingMessage message) {
        return switch (message) {
            case EquipStatusMessage m -> m.msgId();
            case EquipEventMessage m -> m.msgId();
            case EquipDataMessage m -> m.msgId();
            case LineStatusMessage m -> m.msgId();
            case VehicleEventMessage m -> m.msgId();
            case AgvStateMessage m -> "agv:" + m.serialNumber() + ":" + m.headerId() + ":" + m.timestamp();
            case FmsTaskMessage m -> m.msgId();
            case FmsAssignmentMessage m -> m.msgId();
        };
    }
}
