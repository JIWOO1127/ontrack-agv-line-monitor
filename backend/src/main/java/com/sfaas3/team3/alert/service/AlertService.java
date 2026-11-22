package com.sfaas3.team3.alert.service;

import com.sfaas3.team3.alert.domain.Alert;
import com.sfaas3.team3.alert.domain.AlertEventType;
import com.sfaas3.team3.alert.domain.AlertMasterData;
import com.sfaas3.team3.alert.domain.AlertSettings;
import com.sfaas3.team3.alert.domain.AlertStatus;
import com.sfaas3.team3.alert.dto.AlertResponse;
import com.sfaas3.team3.alert.repository.AlertRepository;
import com.sfaas3.team3.common.exception.BusinessException;
import com.sfaas3.team3.common.exception.ErrorCode;
import com.sfaas3.team3.common.realtime.RealtimeChannels;
import com.sfaas3.team3.common.realtime.RealtimePublisher;
import com.sfaas3.team3.tracking.domain.EquipState;
import com.sfaas3.team3.tracking.domain.FmsTask;
import com.sfaas3.team3.tracking.service.CurrentStateStore;
import com.sfaas3.team3.tracking.service.TrackingChange;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.annotation.Transactional;

/**
 * 경보·정지 권고(M9)의 입구. 판단은 계산 클래스(BasicAlertRules, AgvStallJudge, LineStopMarginCalculator, LineStopRiskJudge)가 하고,
 * 여기서는 바뀐 경보를 저장(DB가 원본) → 열린 목록(AlertBook) 갱신 → /topic/alerts 전송을 한 곳에서 한다.
 *
 * - onTrackingChange·evaluate는 판정 스레드 하나(AlertWorker)에서 불린다. 확인(acknowledge)은 HTTP 스레드에서 오므로 synchronized
 * - M8 상태는 CurrentStateStore로만 읽는다. M8 복구(restore) 중에는 알림이 오지 않으므로 경보도 생기지 않는다 (D-044)
 * - 복구 뒤 차체 AGV마다 실시간 state를 한 번 받을 때까지 정지 권고는 판정하지 않는다. 기본 경보는 막지 않는다 (D-065)
 * - 시각은 Clock에서 받는다
 */
public class AlertService {

    private static final Logger log = LoggerFactory.getLogger(AlertService.class);

    private final AlertRepository repository;
    private final RealtimePublisher publisher;
    private final CurrentStateStore store;
    private final AlertBook book;
    // 아래 다섯은 기준정보에서 만든 계산 클래스다. 기준정보 반영(T3-24) 때 reload가 바꾼다(모두 synchronized 안에서만 읽고 쓴다)
    private BasicAlertRules rules;
    private LineStopMarginCalculator calculator;
    private LineStopRiskJudge lineStopJudge;
    private InspectionIdleJudge inspectionJudge;
    private AgvStallJudge stallJudge;
    private boolean masterEmpty; // 기준정보 미등록이면 1초 판정을 건너뛴다 (T3-VVV). reload가 바꾼다
    private final AgvWarmup warmup;
    private final Clock clock;
    private final KitStockSource kitStocks; // 결품 판단용 셀 키트 재고 (T3-93). reload 때도 같은 것을 쓴다
    private final LineMarginRecorder marginHistory; // 여유시간 이력 (T3-100). 바로 돌아온다(저장은 별도 스레드)

    public AlertService(AlertRepository repository, RealtimePublisher publisher, CurrentStateStore store,
                        AlertBook book, BasicAlertRules rules, LineStopMarginCalculator calculator,
                        LineStopRiskJudge lineStopJudge, InspectionIdleJudge inspectionJudge,
                        AgvStallJudge stallJudge, AgvWarmup warmup, Clock clock, KitStockSource kitStocks,
                        LineMarginRecorder marginHistory) {
        this.marginHistory = marginHistory;
        this.repository = repository;
        this.publisher = publisher;
        this.store = store;
        this.book = book;
        this.rules = rules;
        this.calculator = calculator;
        this.lineStopJudge = lineStopJudge;
        this.inspectionJudge = inspectionJudge;
        this.stallJudge = stallJudge;
        this.warmup = warmup;
        this.clock = clock;
        this.kitStocks = kitStocks;
    }

    /** 계산 클래스를 조립한다. ETA는 오늘 버전(AGV 위치 + 거리표, D-056), 검사 라인 다음 차 예상은 아직 없음(D-060) */
    public static AlertService create(AlertRepository repository, RealtimePublisher publisher, CurrentStateStore store,
                                      AlertSettings settings, AlertMasterData master, Clock clock) {
        return create(repository, publisher, store, settings, master, clock, KitStockSource.NONE);
    }

    /** @param kitStocks 셀 키트 재고(이벤트를 받은 값만). 결품을 정지 권고 원인으로 본다 (T3-93) */
    public static AlertService create(AlertRepository repository, RealtimePublisher publisher, CurrentStateStore store,
                                      AlertSettings settings, AlertMasterData master, Clock clock,
                                      KitStockSource kitStocks) {
        return create(repository, publisher, store, settings, master, clock, kitStocks, LineMarginRecorder.NONE);
    }

    /** @param marginHistory 1초 판정의 여유 계산 값을 받아 5초마다 이력으로 남긴다 (T3-100) */
    public static AlertService create(AlertRepository repository, RealtimePublisher publisher, CurrentStateStore store,
                                      AlertSettings settings, AlertMasterData master, Clock clock,
                                      KitStockSource kitStocks, LineMarginRecorder marginHistory) {
        AlertBook book = new AlertBook();
        Judges j = Judges.of(book, store, settings, master, kitStocks);
        AlertService service = new AlertService(repository, publisher, store, book, j.rules(), j.calculator(),
                j.lineStopJudge(), j.inspectionJudge(), j.stallJudge(),
                new AgvWarmup(master.bodyAgvIds(), settings.commLostAfter()), clock, kitStocks, marginHistory);
        service.masterEmpty = master.isEmpty(); // 빈 기준정보로 시작하면 등록(reload) 전까지 판정하지 않는다
        return service;
    }

    /**
     * 기준정보 반영(T3-24) 뒤 새 기준값·기준정보로 계산 클래스를 바꾼다. 다음 판정부터 새 값을 쓴다.
     * 열린 경보(AlertBook)와 재시작 대기(AgvWarmup)는 그대로 두되, 새 기준정보에서 감시 제외된 설비의 통신 경보는 해제한다.
     * 정지 권고 해제 대기 시간은 처음부터 다시 센다(해제가 늦어지는 쪽).
     * AGV 진행 없음도 아직 열리지 않은 후보는 처음부터 다시 센다(열림이 늦어지는 쪽). 열린 것은 그대로 이어 본다.
     * 판정 주기("정지 권고 판정 주기")는 시작할 때 정한 스케줄이라 바꾸지 않는다(AlertRunner, 재시작해야 반영).
     */
    @Transactional
    public synchronized void reload(AlertSettings settings, AlertMasterData master) {
        var previouslyNonMonitored = rules.nonMonitoredEquipIds();
        Judges j = Judges.of(book, store, settings, master, kitStocks);
        this.rules = j.rules();
        this.calculator = j.calculator();
        this.lineStopJudge = j.lineStopJudge();
        this.inspectionJudge = j.inspectionJudge();
        this.stallJudge = j.stallJudge();
        this.masterEmpty = master.isEmpty();
        clearNonMonitoredCommunicationAlerts();
        // M8은 먼저 새 기준정보를 반영해 상태 변경을 알릴 수 있다. 새로 감시 대상이 된 설비가 이미
        // COMM_LOST이면 M9 기준정보 재적재 시 한 번 더 맞춰 새 경보를 연다.
        previouslyNonMonitored.stream()
                .filter(master.equipIds()::contains)
                .filter(equipId -> !master.nonMonitoredEquipIds().contains(equipId))
                .map(store::getEquipment)
                .flatMap(java.util.Optional::stream)
                .filter(equipment -> equipment.state() == EquipState.COMM_LOST)
                .flatMap(equipment -> rules.onEquipment(equipment, clock.instant()).stream())
                .forEach(after -> apply(after, null));
    }

    /** 기준값·기준정보로 만드는 계산 클래스. ETA는 BF 픽업 담당 AGV의 pickup_eta_s, 없으면 AGV 위치 + 거리표(D-056, T3-87), 검사 라인 다음 차 예상은 아직 없음(D-060) */
    private record Judges(BasicAlertRules rules, LineStopMarginCalculator calculator, LineStopRiskJudge lineStopJudge,
                          InspectionIdleJudge inspectionJudge, AgvStallJudge stallJudge) {

        static Judges of(AlertBook book, CurrentStateStore store, AlertSettings settings, AlertMasterData master,
                         KitStockSource kitStocks) {
            // BF 픽업 담당 AGV의 pickup_eta_s가 먼저, 없거나 무효면 쉬는 AGV 위치 + 거리표 (T3-87)
            EtaSource eta = new BfPickupEtaSource(store, master, book,
                    new AgvPositionEtaSource(store, master, settings, book), BfPickupEtaSource.DEFAULT_STALE_AFTER);
            String inverter = master.inverterEquipIds().stream().sorted().findFirst().orElse(null);
            return new Judges(new BasicAlertRules(book, master.inverterEquipIds(), master.nonMonitoredEquipIds()),
                    new LineStopMarginCalculator(store, master, settings, eta, kitStocks),
                    new LineStopRiskJudge(settings, master.bfZone()),
                    inverter == null ? null
                            : new InspectionIdleJudge(settings, InspectionIdleJudge.NextArrivalEstimator.NOT_YET,
                                    inverter),
                    new AgvStallJudge(book, store, settings));
        }
    }

    /** 재시작 복구: DB의 열린 경보를 목록에 넣고, 감시 제외 설비의 남은 통신 경보만 저장·전송 경로로 해제한다. */
    @Transactional
    public synchronized void restore() {
        List<Alert> active = repository.findActive();
        book.restore(active);
        clearNonMonitoredCommunicationAlerts();
        warmup.start(clock.instant()); // 복구한 AGV는 남은 노드 수를 모른다: 실시간 state를 기다린다 (D-065)
        log.info("M9 복구: 열린 경보 {}건, 정지 권고는 차체 AGV state {}대를 받은 뒤(최대 {}초) 판정",
                book.all().size(), warmup.waiting().size(), warmup.maxWait().toSeconds());
    }

    private void clearNonMonitoredCommunicationAlerts() {
        Instant now = clock.instant();
        rules.clearNonMonitoredCommunicationAlerts(now).forEach(after -> apply(after, null));
    }

    /** M8 상태 변화 → 기본 경보(B07, B15) */
    @Transactional
    public synchronized void onTrackingChange(TrackingChange change) {
        Instant now = clock.instant();
        List<Alert> changed = switch (change.kind()) {
            case EQUIPMENT -> store.getEquipment(change.id()).map(s -> rules.onEquipment(s, now)).orElse(List.of());
            case LINE -> store.getLine(change.id()).map(s -> rules.onLine(s, now)).orElse(List.of());
            case AGV -> store.getAgv(change.id()).map(s -> {
                if (!s.commLost()) {
                    warmup.received(s.agvId()); // 통신 끊김으로 바뀐 알림은 받은 것으로 치지 않는다
                }
                // 끊겼을 때만 order_id로 FMS task를 찾는다. 운반 중인지는 AgvCommLostNotes가 남은 노드와 함께 본다 (T3-61)
                FmsTask task = s.commLost() && s.orderId() != null ? store.getTask(s.orderId()).orElse(null) : null;
                return rules.onAgv(s, task, now);
            }).orElse(List.of());
            case VEHICLE -> List.of(); // 차량 변화는 1초 판정에서 본다
            case TASK -> List.of();    // FMS task는 아직 경보에 쓰지 않는다 (M9 연결은 다음 작업, decision D-069)
            case KIT_STOCK -> List.of(); // 키트 결품은 1초 판정의 정지 권고 원인 줄(KIT_SHORTAGE)로 본다 (T3-93)
        };
        changed.forEach(after -> apply(after, null));
    }

    /** 1초 판정 (운영 기준 "정지 권고 판정 주기"): AGV 진행 없음, 메인 라인 정지 권고, 검사 라인 대기 권고(자리) */
    @Transactional
    public synchronized void evaluate() {
        Instant now = clock.instant();
        if (masterEmpty) {
            return; // 기준정보 미등록: 판정할 BF·AGV·설비가 없다. 등록(reload) 뒤 다음 주기부터 판정
        }
        if (!warmupDone(now)) {
            return; // 재시작 직후: 진행 없음·정지 권고는 열지도, 바꾸지도 않는다
        }
        // 진행 없음을 먼저 판정한다: 정지 권고 ETA가 열린 AGV_STALLED를 보고 그 AGV를 쉬는 AGV에서 뺀다 (T3-75)
        stallJudge.judge(now).forEach(after -> apply(after, null));
        Alert current = book.active(lineStopJudge.key()).orElse(null);
        MarginResult result = calculator.calculate(now).orElse(null);
        lineStopJudge.judge(current, result, calculator.lineBlocked(), now).ifPresent(after -> apply(after, null));
        // 여유시간 이력: 판정 뒤 열린 단계와 함께 넘긴다. 5초에 1건만 대기열에 넣고 바로 돌아온다 (T3-100)
        marginHistory.offer(now, result == null ? null : result.calc(),
                book.active(lineStopJudge.key()).map(Alert::level).orElse(null));
        if (inspectionJudge != null) {
            inspectionJudge.judge(book.active(inspectionJudge.key()).orElse(null), now)
                    .ifPresent(after -> apply(after, null));
        }
    }

    /** 재시작 뒤 기다림이 끝났는가. 끝나는 순간 한 번 로그를 남긴다 (받지 못한 AGV는 M8이 곧 통신 끊김으로 바꾼다) */
    private boolean warmupDone(Instant now) {
        if (!warmup.started()) {
            return true;
        }
        if (!warmup.ready(now)) {
            return false;
        }
        List<String> missing = warmup.waiting();
        if (missing.isEmpty()) {
            log.info("M9: 차체 AGV state를 모두 받아 정지 권고 판정을 시작한다");
        } else {
            log.warn("M9: {}초 동안 state가 안 온 차체 AGV {}를 기다리지 않고 정지 권고 판정을 시작한다",
                    warmup.maxWait().toSeconds(), missing);
        }
        warmup.finish();
        return true;
    }

    /** 관제 요원 확인. 이미 확인했거나 해제됐으면 409 CONFLICT, 없으면 404 (decision D-061) */
    @Transactional
    public synchronized AlertResponse acknowledge(long id, String employeeNo) {
        Alert alert = book.findById(id).or(() -> repository.findById(id))
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "경보를 찾을 수 없습니다."));
        if (alert.status() == AlertStatus.ACKED) {
            throw new BusinessException(ErrorCode.CONFLICT, "이미 확인한 경보입니다.");
        }
        if (alert.status() == AlertStatus.CLEARED) {
            throw new BusinessException(ErrorCode.CONFLICT, "이미 해제된 경보입니다.");
        }
        return AlertResponse.from(save(alert, alert.acknowledge(employeeNo, clock.instant()), employeeNo));
    }

    /** @param status null이면 열린 것 + 최근 해제. OPEN·ACKED·CLEARED 말고는 400 */
    @Transactional(readOnly = true)
    public List<AlertResponse> list(String status) {
        AlertStatus filter = null;
        if (status != null) {
            try {
                filter = AlertStatus.valueOf(status);
            } catch (IllegalArgumentException e) {
                throw new BusinessException(ErrorCode.VALIDATION_ERROR, "status는 OPEN, ACKED, CLEARED 중 하나입니다.");
            }
        }
        return repository.findRecent(filter).stream().map(AlertResponse::from).toList();
    }

    @Transactional(readOnly = true)
    public AlertResponse get(long id) {
        return repository.findById(id).map(AlertResponse::from)
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "경보를 찾을 수 없습니다."));
    }

    /** 계산 클래스가 돌려준 바뀐 경보. 바뀌기 전 값은 열린 목록에서 찾는다 */
    private void apply(Alert after, String actor) {
        save(book.active(after.key()).orElse(null), after, actor);
    }

    private Alert save(Alert before, Alert after, String actor) {
        Alert saved = repository.save(after, AlertEventType.of(before, after), actor);
        book.put(saved);
        try {
            publisher.publish(RealtimeChannels.ALERTS, AlertResponse.from(saved));
        } catch (RuntimeException e) { // 화면 전송이 실패해도 저장은 그대로 둔다
            log.warn("경보 전송 실패 id={}", saved.id(), e);
        }
        return saved;
    }
}
