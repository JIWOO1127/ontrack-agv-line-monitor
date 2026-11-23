package com.sfaas3.team3.fms.mqtt.adapter;

import com.sfaas3.team3.fms.cell.domain.CellSelector;
import com.sfaas3.team3.fms.cell.domain.CellSelector.CellStatus;
import com.sfaas3.team3.fms.charge.domain.ChargeManager;
import com.sfaas3.team3.fms.charge.domain.ChargeRouting;
import com.sfaas3.team3.fms.dispatch.domain.Dispatcher;
import com.sfaas3.team3.fms.fleet.domain.FleetRegistry;
import com.sfaas3.team3.fms.journal.adapter.JournalingMessageBus;
import com.sfaas3.team3.fms.journal.adapter.ResyncResponder;
import com.sfaas3.team3.fms.journal.domain.FmsJournal;
import com.sfaas3.team3.fms.masterdata.adapter.MasterDataLoader;
import com.sfaas3.team3.fms.masterdata.domain.MasterData;
import com.sfaas3.team3.fms.mqtt.FmsMessages;
import com.sfaas3.team3.fms.mqtt.FmsMqttHandler;
import com.sfaas3.team3.fms.mqtt.VdaOrderBuilder;
import com.sfaas3.team3.fms.park.domain.ParkPolicy;
import com.sfaas3.team3.fms.park.domain.PreStagePolicy;
import com.sfaas3.team3.fms.park.domain.PreStageRoutes;
import com.sfaas3.team3.fms.route.domain.Route;
import com.sfaas3.team3.fms.route.domain.RouteException;
import com.sfaas3.team3.fms.route.domain.RouteFinder;
import com.sfaas3.team3.fms.task.domain.TaskBoard;
import com.sfaas3.team3.fms.traffic.adapter.TrafficMapLoader;
import com.sfaas3.team3.fms.traffic.domain.ReservationTrafficManager;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 실제 실행 조립: 기준정보 로드 → 도메인 → {@link FmsMqttHandler} → Paho 버스, 그리고 `tick()` 주기 실행.
 * Spring 없이도 만들어져 테스트된다(Spring 은 {@link FmsConfiguration} 이 이 객체의 start/stop 만 부른다).
 *
 * <p>시작 순서: 기준정보 로드(없거나 틀리면 시작하지 않음) → 핸들러 구독 등록 → 브로커 연결(재시도) → tick 시작.
 * 구독은 연결 전에 등록해 두어, retained 계획이 연결 직후 도착해도 놓치지 않는다.
 * 종료 순서: tick 중지 → 브로커 정상 종료(DISCONNECT).
 */
public final class FmsRuntime {
    private static final Logger LOG = LoggerFactory.getLogger(FmsRuntime.class);

    /** @param connectAttempts 브로커가 아직 안 떴을 때 연결을 시도하는 횟수(1초 간격) */
    public record Config(String mqttUrl, String clientId, Path masterDataDir, Duration tickEvery,
                         int connectAttempts) {
        public Config {
            if (tickEvery.isNegative() || tickEvery.isZero()) {
                throw new IllegalArgumentException("tick 주기는 0 보다 커야 한다: " + tickEvery);
            }
        }
    }

    /**
     * 점유(T3-42) 설정. 기본은 꺼짐. 켜면 기준정보 nodes·edges 로 {@link TrafficMapLoader}가 배치를 만든다.
     *
     * @param lookaheadSteps 한 AGV 가 지금 위치보다 몇 걸음(간선) 앞까지 허가받는가(1 이상)
     * @param reportAfter    이만큼 기다린 AGV 부터 task 를 BLOCKED 로 알린다(0 이상)
     */
    public record TrafficConfig(boolean enabled, int lookaheadSteps, Duration reportAfter) {
        public static TrafficConfig off() {
            return new TrafficConfig(false, 1, Duration.ZERO);
        }
    }

    /**
     * 2구간 선행 대기(T3-ZZZ) 설정. 기본은 꺼짐. 기준정보는 바꾸지 않고 환경 변수로만 켠다(계획 D1).
     *
     * @param margin  예상 끝보다 이만큼 먼저 도킹에 닿게 보낸다(기본 20초: 도킹 접근·교차로 저속을 계산하지 않아 크게)
     * @param timeout 예상 끝(또는 예상 도착) + 이 시간이 지나면 선행 대기를 푼다(기본 60초)
     */
    public record PreStageConfig(boolean enabled, Duration margin, Duration timeout) {
        public static PreStageConfig off() {
            return new PreStageConfig(false, PreStagePolicy.Settings.DEFAULT_MARGIN,
                    PreStagePolicy.Settings.DEFAULT_TIMEOUT);
        }
    }

    private final Config cfg;
    private final MasterData masterData;
    private final PahoMessageBus bus;
    private final FmsMqttHandler handler;
    private final FmsJournal journal;      // T3-73 배차 기록 보관(꺼져 있으면 NOOP)
    private final Duration retention;
    private final ResyncResponder resync;
    private ScheduledExecutorService ticker;
    private volatile long ticks;
    private volatile long tickFailures;
    private boolean started;
    private final boolean trafficEnabled;
    private final boolean preStageEnabled; // T3-115: 기본값 확인용
    private final Clock clock;

    public FmsRuntime(Config cfg, Clock clock) throws org.eclipse.paho.client.mqttv3.MqttException {
        this(cfg, clock, TrafficConfig.off(), FmsJournal.NOOP, Duration.ofHours(24));
    }

    public FmsRuntime(Config cfg, Clock clock, TrafficConfig traffic) throws org.eclipse.paho.client.mqttv3.MqttException {
        this(cfg, clock, traffic, FmsJournal.NOOP, Duration.ofHours(24));
    }

    /** @param journal fms/task·fms/assignment 보관소(T3-73), @param retention 보관 기간(1분마다 지난 것을 지운다) */
    public FmsRuntime(Config cfg, Clock clock, FmsJournal journal, Duration retention)
            throws org.eclipse.paho.client.mqttv3.MqttException {
        this(cfg, clock, TrafficConfig.off(), journal, retention);
    }

    /** 점유(T3-42) 설정 + 배차 기록 보관(T3-73). 선행 대기는 꺼짐. */
    public FmsRuntime(Config cfg, Clock clock, TrafficConfig traffic, FmsJournal journal, Duration retention)
            throws org.eclipse.paho.client.mqttv3.MqttException {
        this(cfg, clock, traffic, journal, retention, PreStageConfig.off());
    }

    /** 전체 조립: 점유(T3-42) + 배차 기록 보관(T3-73) + 선행 대기(T3-ZZZ). 다른 생성자는 모두 여기로 온다. */
    public FmsRuntime(Config cfg, Clock clock, TrafficConfig traffic, FmsJournal journal, Duration retention,
            PreStageConfig preStage) throws org.eclipse.paho.client.mqttv3.MqttException {
        this.cfg = cfg;
        this.journal = journal;
        this.retention = retention;
        this.clock = clock;
        this.masterData = MasterDataLoader.load(cfg.masterDataDir());
        TaskBoard board = new TaskBoard(clock, masterData.settings().bufferStation(),
                masterData.settings().inspectionStation(), masterData::nodeOfStation, spec -> {
                    var rule = masterData.specs().get(spec);
                    return rule == null || rule.defaultCell() != null; // 셀 단계가 없는 사양(CHASSIS)은 false
                }, TaskBoard.startRevisionAt(clock.instant())); // 재시작 뒤 revision 이 이전보다 커야 OnTrack 이 받는다
        FleetRegistry fleet = new FleetRegistry(clock, masterData.settings().commLost(),
                masterData.settings().reassignWait(), masterData.settings().agvStallAfter(),
                masterData.agvs().keySet());
        RouteFinder routes = new RouteFinder(masterData.graph());
        Dispatcher dispatcher = new Dispatcher(masterData, routes, new CellSelector());
        this.bus = new PahoMessageBus(PahoMessageBus.Config.of(cfg.mqttUrl(), cfg.clientId()));
        this.handler = new FmsMqttHandler(new JournalingMessageBus(bus, journal, clock), board, fleet, dispatcher, VdaOrderBuilder.defaults(clock),
                FmsMessages.from(clock, masterData), id -> new CellStatus(id, false, false), masterData::kitPolicy);
        java.util.function.Predicate<String> chargeExcluded = id -> false;
        if (masterData.chargeSettings() != null) { // 기준정보에 충전 기준이 있을 때만 충전 관리를 켠다
            ChargeManager charge = new ChargeManager(masterData.chargeSettings(), masterData.chargeZoneOfAgv());
            chargeExcluded = charge::excludedFromAssignment;
            handler.enableCharge(charge, new ChargeRouting(masterData, routes, fleet, masterData.chargeSettings()));
        }
        this.trafficEnabled = traffic.enabled();
        if (traffic.enabled()) {
            handler.setTraffic(new ReservationTrafficManager(TrafficMapLoader.load(cfg.masterDataDir()), clock,
                    traffic.reportAfter(), traffic.lookaheadSteps()));
            // 일 없이 남의 길을 막는 AGV 를 자기 대기 자리로(대기 시간 복귀와 같은 경로)
            handler.setParking((agv, from) -> pathHome(routes, agv, from));
        }
        // 배차 제외: 충전 대상 + 복귀 order 가 열린 AGV(T3-92, 복귀가 꺼져 있으면 항상 false)
        java.util.function.Predicate<String> excluded = chargeExcluded;
        dispatcher.excludeWhen(id -> excluded.test(id) || handler.parkOrderOpen(id));
        if (masterData.settings().parkReturnEnabled()) { // T3-92: 운영 기준 "대기 자리 복귀"가 켜짐일 때만(기본 꺼짐)
            java.util.Map<String, MasterData.AgvType> types = new java.util.LinkedHashMap<>();
            masterData.agvs().forEach((id, p) -> types.put(id, p.type()));
            handler.enablePark(new ParkPolicy(masterData.settings().parkReturnAfter(), masterData.homeNodeOfAgv(), types),
                    (agv, from) -> pathHome(routes, agv, from));
        }
        this.preStageEnabled = preStage.enabled();
        if (preStage.enabled()) { // T3-111: FMS_PRESTAGE_ENABLED (T3-115부터 기본 켜짐)
            enablePreStage(routes, preStage);
        }
        this.resync = new ResyncResponder(bus, journal); // 다시 보낼 때는 원래 bus(또 남기지 않게)
    }

    /** 선행 대기 정책을 기준정보로 만들어 핸들러에 붙인다. 사이클은 구역 시트(zones.json)를 읽기만 한다. */
    private void enablePreStage(RouteFinder routes, PreStageConfig cfgPreStage) {
        java.util.Map<String, MasterData.AgvType> types = new java.util.LinkedHashMap<>();
        masterData.agvs().forEach((id, p) -> types.put(id, p.type()));
        java.util.Map<String, String> defaultCellOfSpec = new java.util.LinkedHashMap<>();
        masterData.specs().forEach((spec, rule) -> {
            if (rule.defaultCell() != null) {
                defaultCellOfSpec.put(spec, rule.defaultCell());
            }
        });
        java.util.Map<String, Duration> cycles = MasterDataLoader.cellCycles(cfg.masterDataDir());
        PreStagePolicy policy = new PreStagePolicy(
                new PreStagePolicy.Settings(true, cfgPreStage.margin(), cfgPreStage.timeout()),
                masterData.settings().emptySpeedMps(), cycles, defaultCellOfSpec, types);
        handler.enablePreStage(policy, new PreStageRoutes() {
            @Override
            public java.util.Optional<Route> find(String agvId, String from, String to) {
                MasterData.AgvProfile profile = masterData.agvs().get(agvId);
                if (profile == null || from == null || to == null) {
                    return java.util.Optional.empty();
                }
                try {
                    return java.util.Optional.of(routes.find(from, to, profile.network()));
                } catch (RouteException e) {
                    return java.util.Optional.empty();
                }
            }

            @Override
            public java.util.Optional<String> dockOf(String cellId) {
                return masterData.nodeOfStation(cellId); // 구역 ID(S2) → 차체 도킹 노드(D_S2)
            }
        });
        LOG.info("FMS prestage on: margin={}s timeout={}s cycles={}", cfgPreStage.margin().toSeconds(),
                cfgPreStage.timeout().toSeconds(), cycles);
    }

    public boolean trafficEnabled() {
        return trafficEnabled;
    }

    /** 2구간 선행 대기를 켰는가(T3-111). 기본값 확인용(T3-115) */
    public boolean preStageEnabled() {
        return preStageEnabled;
    }

    /** AGV 의 통로망 안에서 지금 노드 → 자기 대기 자리 노드 최단 경로. 대기 자리나 길이 없으면 비어 있다. */
    private java.util.Optional<java.util.List<String>> pathHome(RouteFinder routes, String agv, String from) {
        String home = masterData.homeNodeOfAgv().get(agv);
        MasterData.AgvProfile profile = masterData.agvs().get(agv);
        if (home == null || profile == null || from == null) {
            return java.util.Optional.empty();
        }
        try {
            return java.util.Optional.of(routes.find(from, home, profile.network()).nodePath());
        } catch (RouteException e) {
            return java.util.Optional.empty();
        }
    }

    public synchronized void start() {
        if (started) {
            return;
        }
        handler.start();
        resync.start(); // 구독은 연결 전에 등록한다
        connectWithRetry();
        ticker = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "fms-tick");
            t.setDaemon(false); // 이 스레드가 프로세스를 살려 둔다(웹 서버가 없는 앱)
            return t;
        });
        ticker.scheduleWithFixedDelay(this::tickOnce, cfg.tickEvery().toMillis(), cfg.tickEvery().toMillis(),
                TimeUnit.MILLISECONDS);
        ticker.scheduleWithFixedDelay(this::trimJournal, 1, 1, TimeUnit.MINUTES);
        started = true;
        LOG.info("FMS started: broker={} clientId={} agvs={} tick={}ms", cfg.mqttUrl(), cfg.clientId(),
                masterData.agvs().keySet(), cfg.tickEvery().toMillis());
    }

    private void tickOnce() {
        try {
            handler.tick();
            ticks++;
        } catch (Throwable e) { // 예외가 새면 scheduleWithFixedDelay 가 멈추므로 삼키고 센다
            tickFailures++;
            LOG.error("tick failed", e);
        }
    }

    /** 보관 기간이 지난 기록을 지운다. 실패해도(Redis 끊김) 다음 주기에 다시 한다. */
    void trimJournal() {
        try {
            journal.trim(clock.instant().minus(retention));
        } catch (RuntimeException e) {
            LOG.warn("journal trim failed: {}", e.toString());
        }
    }

    private void connectWithRetry() {
        RuntimeException last = null;
        for (int i = 1; i <= Math.max(1, cfg.connectAttempts()); i++) {
            try {
                bus.connect();
                return;
            } catch (Exception e) {
                last = new IllegalStateException("MQTT 연결 실패(" + i + "/" + cfg.connectAttempts() + "): "
                        + cfg.mqttUrl() + " — " + e.getMessage(), e);
                LOG.warn(last.getMessage());
                try {
                    Thread.sleep(1000);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        closeQuietly();
        throw last;
    }

    /** tick 중지 → 브로커 정상 종료. 여러 번 불러도 안전하다. */
    public synchronized void stop() {
        if (ticker != null) {
            ticker.shutdown();
            try {
                if (!ticker.awaitTermination(5, TimeUnit.SECONDS)) {
                    ticker.shutdownNow();
                }
            } catch (InterruptedException e) {
                ticker.shutdownNow();
                Thread.currentThread().interrupt();
            }
            ticker = null;
        }
        closeQuietly();
        started = false;
        LOG.info("FMS stopped (ticks={}, tickFailures={})", ticks, tickFailures);
    }

    private void closeQuietly() {
        try {
            bus.close();
        } catch (Exception e) {
            LOG.warn("MQTT close: {}", e.getMessage());
        }
    }

    public ResyncResponder resync() {
        return resync;
    }

    public FmsMqttHandler handler() {
        return handler;
    }

    public PahoMessageBus bus() {
        return bus;
    }

    public MasterData masterData() {
        return masterData;
    }

    public long ticks() {
        return ticks;
    }

    public long tickFailures() {
        return tickFailures;
    }
}
