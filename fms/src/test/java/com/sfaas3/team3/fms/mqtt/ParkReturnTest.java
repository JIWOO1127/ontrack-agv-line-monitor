package com.sfaas3.team3.fms.mqtt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sfaas3.team3.fms.TestWorld.MutableClock;
import com.sfaas3.team3.fms.cell.domain.CellSelector;
import com.sfaas3.team3.fms.cell.domain.CellSelector.CellStatus;
import com.sfaas3.team3.fms.charge.domain.ChargeManager;
import com.sfaas3.team3.fms.charge.domain.ChargeRouting;
import com.sfaas3.team3.fms.charge.domain.ChargeSettings;
import com.sfaas3.team3.fms.charge.domain.ChargeSettings.Charger;
import com.sfaas3.team3.fms.charge.domain.ChargeState;
import com.sfaas3.team3.fms.dispatch.domain.Dispatcher;
import com.sfaas3.team3.fms.fleet.domain.FleetRegistry;
import com.sfaas3.team3.fms.masterdata.domain.Graph;
import com.sfaas3.team3.fms.masterdata.domain.MasterData;
import com.sfaas3.team3.fms.masterdata.domain.MasterData.AgvProfile;
import com.sfaas3.team3.fms.masterdata.domain.MasterData.AgvType;
import com.sfaas3.team3.fms.masterdata.domain.MasterData.KitPolicy;
import com.sfaas3.team3.fms.masterdata.domain.MasterData.SpecRule;
import com.sfaas3.team3.fms.masterdata.domain.MasterData.Station;
import com.sfaas3.team3.fms.park.domain.ParkPolicy;
import com.sfaas3.team3.fms.route.domain.RouteException;
import com.sfaas3.team3.fms.route.domain.RouteFinder;
import com.sfaas3.team3.fms.task.domain.Task;
import com.sfaas3.team3.fms.task.domain.TaskBoard;
import com.sfaas3.team3.fms.task.domain.TaskType;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * T3-92: 일 없는 AGV 를 대기 시간 뒤 자기 대기 자리(home_station 노드)로 보낸다. 충전 order 와 같은 방식(fms/task 없음).
 *
 * <pre>
 *  차체:  P1 -3- J1 -10- J2 -6- N_S1        home: B01=P1, B02=P2, B03=H3
 *               |4 |5    |2 |7 |3
 *            N_BF D_CHB1 P2 N_Q1 H3     (J2-D_CHB2 4)
 *  부품:  N_BF -1- PX -2- PY -2- PZ      home: P01=PZ (ST-KT=PX, ST-S2-S=PY)
 * </pre>
 */
class ParkReturnTest {
    static final JsonMapper JSON = JsonMapper.builder().build();
    static final String ORDER_FILTER = "uagv/v2/ontrack/+/order";
    static final Duration WAIT = Duration.ofSeconds(10);
    static final Map<String, String> HOMES = Map.of("AGV-B01", "P1", "AGV-B02", "P2", "AGV-B03", "H3",
            "AGV-P01", "PZ");
    static final List<KitPolicy> KITS = List.of(new KitPolicy("S2", "KIT-S2", 6, 8, 3, 5));

    MutableClock clock;
    InMemoryMessageBus bus;
    FmsMqttHandler handler;
    TaskBoard board;
    FleetRegistry fleet;
    ChargeManager charge;
    RouteFinder routes;
    MasterData md;
    int msg = 0;

    @BeforeEach
    void setUp() {
        build(true);
    }

    void build(boolean parkOn) {
        clock = new MutableClock(Instant.parse("2026-11-16T01:00:00Z"));
        Graph g = Graph.builder()
                .addBidirectional("N_BF", "J1", 4, "BODY").addBidirectional("P1", "J1", 3, "BODY")
                .addBidirectional("J1", "J2", 10, "BODY").addBidirectional("P2", "J2", 2, "BODY")
                .addBidirectional("J2", "N_S1", 6, "BODY").addBidirectional("J2", "N_Q1", 7, "BODY")
                .addBidirectional("J2", "H3", 3, "BODY")
                .addBidirectional("J1", "D_CHB1", 5, "BODY").addBidirectional("J2", "D_CHB2", 4, "BODY")
                .addBidirectional("N_BF", "PX", 1, "PARTS").addBidirectional("PX", "PY", 2, "PARTS")
                .addBidirectional("PY", "PZ", 2, "PARTS")
                .build();
        Map<String, Station> stations = new LinkedHashMap<>();
        stations.put("BF", new Station("BF", "N_BF"));
        stations.put("S1", new Station("S1", "N_S1"));
        stations.put("Q1", new Station("Q1", "N_Q1"));
        stations.put("ST-CHB-1", new Station("ST-CHB-1", "D_CHB1"));
        stations.put("ST-CHB-2", new Station("ST-CHB-2", "D_CHB2"));
        stations.put("ST-KT", new Station("ST-KT", "PX"));
        stations.put("ST-S2-S", new Station("ST-S2-S", "PY"));
        Map<String, AgvProfile> agvs = new LinkedHashMap<>();
        for (String id : List.of("AGV-B01", "AGV-B02", "AGV-B03")) {
            agvs.put(id, new AgvProfile(id, AgvType.BODY, "BODY"));
        }
        agvs.put("AGV-P01", new AgvProfile("AGV-P01", AgvType.PARTS, "PARTS"));
        md = new MasterData(g, stations, agvs, Map.of("CARGO", new SpecRule("CARGO", "S1", "S1")),
                MasterData.Settings.defaults());
        board = new TaskBoard(clock, "BF", "Q1", md::nodeOfStation, spec -> true);
        fleet = new FleetRegistry(clock, Duration.ofSeconds(5), agvs.keySet());
        routes = new RouteFinder(g);
        Dispatcher dispatcher = new Dispatcher(md, routes, new CellSelector());
        ChargeSettings settings = new ChargeSettings(20, 80,
                List.of(new Charger("ST-CHB-1", "CH-B"), new Charger("ST-CHB-2", "CH-B")));
        charge = new ChargeManager(settings, Map.of("AGV-B01", "CH-B", "AGV-B02", "CH-B", "AGV-B03", "CH-B"));
        bus = new InMemoryMessageBus();
        handler = new FmsMqttHandler(bus, board, fleet, dispatcher, VdaOrderBuilder.defaults(clock),
                new FmsMessages(clock), id -> new CellStatus(id, false, false),
                (zone, kit) -> KITS.stream().filter(p -> p.zoneId().equals(zone) && p.kitCode().equals(kit)).findFirst());
        handler.enableCharge(charge, new ChargeRouting(md, routes, fleet, settings));
        // 런타임(FmsRuntime)과 같은 배차 제외: 충전 대상 + 복귀 order 가 열린 AGV
        dispatcher.excludeWhen(id -> charge.excludedFromAssignment(id) || handler.parkOrderOpen(id));
        if (parkOn) {
            Map<String, AgvType> types = new LinkedHashMap<>();
            md.agvs().forEach((id, p) -> types.put(id, p.type()));
            handler.enablePark(new ParkPolicy(WAIT, HOMES, types), this::pathHome);
        }
        handler.start();
    }

    /** 런타임과 같은 일: AGV 의 통로망 안에서 지금 노드 → 자기 home 노드 최단 경로. */
    Optional<List<String>> pathHome(String agv, String from) {
        String home = HOMES.get(agv);
        try {
            return Optional.of(routes.find(from, home, md.agvs().get(agv).network()).nodePath());
        } catch (RouteException e) {
            return Optional.empty();
        }
    }

    // ---- 도우미 ----
    void state(String agv, String orderId, String node, double battery, boolean driving, boolean routeEmpty,
            String actions) {
        bus.publish(Topics.agvState(agv), "{\"orderId\":\"" + orderId + "\",\"lastNodeId\":\"" + node
                + "\",\"driving\":" + driving + ",\"loads\":[],\"batteryState\":{\"batteryCharge\":" + battery
                + "},\"errors\":[],\"nodeStates\":" + (routeEmpty ? "[]" : "[{\"nodeId\":\"x\"}]")
                + ",\"edgeStates\":" + (routeEmpty ? "[]" : "[{}]") + ",\"actionStates\":[" + actions + "]}");
    }

    void idle(String agv, String node, double battery) {
        state(agv, "", node, battery, false, true, "");
    }

    void idle(String agv, String node) {
        idle(agv, node, 80.0);
    }

    /** 시간을 흘리며 매초 tick (보고가 끊기지 않게 함께 보낼 AGV 는 keepAlive). */
    void waitSeconds(int seconds, Runnable keepAlive) {
        for (int i = 0; i < seconds; i++) {
            clock.advance(Duration.ofSeconds(1));
            keepAlive.run();
            handler.tick();
        }
    }

    List<JsonNode> ordersTo(String agv) throws Exception {
        List<JsonNode> out = new ArrayList<>();
        for (String p : bus.publishedTo(ORDER_FILTER)) {
            JsonNode n = JSON.readTree(p);
            if (agv.equals(n.get("serialNumber").asString())) {
                out.add(n);
            }
        }
        return out;
    }

    List<JsonNode> parkOrdersTo(String agv) throws Exception {
        return ordersTo(agv).stream().filter(o -> o.get("orderId").asString().startsWith("PARK-")).toList();
    }

    List<JsonNode> chargeOrdersTo(String agv) throws Exception {
        return ordersTo(agv).stream().filter(o -> o.get("orderId").asString().startsWith("CHG-")).toList();
    }

    List<JsonNode> instantActionsTo(String agv) throws Exception {
        List<JsonNode> out = new ArrayList<>();
        for (String p : bus.publishedTo(Topics.agvInstantActions(agv))) {
            out.add(JSON.readTree(p));
        }
        return out;
    }

    static List<String> nodesOf(JsonNode order) {
        List<String> nodes = new ArrayList<>();
        order.get("nodes").forEach(n -> nodes.add(n.get("nodeId").asString()));
        return nodes;
    }

    static String last(List<String> xs) {
        return xs.get(xs.size() - 1);
    }

    void oneCarArrivesAtBf() {
        bus.publish(Topics.PLAN_RELEASED, FmsMqttHandlerTest.ONE_CAR_PLAN);
        handler.onBodyRegistered("PLAN-1", 1, "V1");
        handler.onStep("V1", "BF", "ARRIVE", null);
    }

    // ---- 1. 대기 시간 뒤 자기 대기 자리로 ----
    @Test
    void idleAgvsGoToTheirOwnHomeAfterTheWait() throws Exception {
        idle("AGV-B01", "N_S1");
        idle("AGV-B02", "N_Q1");
        waitSeconds(10, () -> { idle("AGV-B01", "N_S1"); idle("AGV-B02", "N_Q1"); });

        List<JsonNode> b1 = parkOrdersTo("AGV-B01");
        List<JsonNode> b2 = parkOrdersTo("AGV-B02");
        assertEquals(1, b1.size(), "B01 복귀 order 하나");
        assertEquals(1, b2.size(), "B02 복귀 order 하나");
        assertEquals(List.of("N_S1", "J2", "J1", "P1"), nodesOf(b1.get(0)), "B01 은 자기 집 P1 으로");
        assertEquals(List.of("N_Q1", "J2", "P2"), nodesOf(b2.get(0)), "B02 는 자기 집 P2 로");
        assertTrue(bus.publishedTo(Topics.FMS_TASK).isEmpty(), "fms/task 를 내지 않는다");
        assertTrue(bus.publishedTo(Topics.FMS_ASSIGNMENT).isEmpty(), "fms/assignment 를 내지 않는다");
    }

    // ---- 2. 대기 시간 전에는 보내지 않는다 ----
    @Test
    void noOrderBeforeTheWaitIsOver() throws Exception {
        idle("AGV-B01", "N_S1");
        waitSeconds(9, () -> idle("AGV-B01", "N_S1"));
        assertTrue(ordersTo("AGV-B01").isEmpty(), "9초에는 아직");
        waitSeconds(1, () -> idle("AGV-B01", "N_S1"));
        assertEquals(1, parkOrdersTo("AGV-B01").size(), "10초에 보낸다");
    }

    @Test
    void theWaitStartsOverWhenTheAgvWasBusyInBetween() throws Exception {
        idle("AGV-B01", "N_S1");
        waitSeconds(6, () -> idle("AGV-B01", "N_S1"));
        state("AGV-B01", "", "J2", 80.0, true, true, ""); // 잠깐 움직였다(멈춤이 아님 → 조건이 깨짐)
        waitSeconds(6, () -> idle("AGV-B01", "J2")); // 첫 멈춤 보고(+1초)부터 다시 잰다 → 5초 지남
        assertTrue(ordersTo("AGV-B01").isEmpty(), "처음부터 12초지만 다시 멈춘 뒤로는 5초: 아직");
        waitSeconds(5, () -> idle("AGV-B01", "J2"));
        assertEquals(1, parkOrdersTo("AGV-B01").size());
    }

    // ---- 3. 이미 집이면 보내지 않는다 ----
    @Test
    void agvAlreadyAtHomeIsNotSent() throws Exception {
        idle("AGV-B01", "P1");
        waitSeconds(60, () -> idle("AGV-B01", "P1"));
        assertTrue(ordersTo("AGV-B01").isEmpty());
    }

    // ---- 4. 충전 우선 ----
    @Test
    void lowBatteryAgvGetsAChargeOrderAndNoParkOrder() throws Exception {
        idle("AGV-B01", "N_S1", 15.0);
        waitSeconds(30, () -> idle("AGV-B01", "J1", 15.0)); // 충전소로 가는 중(멈춰 보고)
        assertEquals(1, chargeOrdersTo("AGV-B01").size());
        assertTrue(parkOrdersTo("AGV-B01").isEmpty(), "충전 관련 상태면 복귀하지 않는다");
    }

    @Test
    void afterChargingTheAgvGoesHomeAfterTheWait() throws Exception {
        idle("AGV-B01", "D_CHB1", 15.0);
        String chg = chargeOrdersTo("AGV-B01").get(0).get("orderId").asString();
        state("AGV-B01", chg, "D_CHB1", 15.0, false, true, "");
        assertEquals(ChargeState.CHARGING, charge.state("AGV-B01"));
        state("AGV-B01", chg, "D_CHB1", 85.0, false, true, "");
        assertEquals(ChargeState.NONE, charge.state("AGV-B01"), "충전 완료");
        waitSeconds(9, () -> state("AGV-B01", chg, "D_CHB1", 85.0, false, true, ""));
        assertTrue(parkOrdersTo("AGV-B01").isEmpty());
        waitSeconds(1, () -> state("AGV-B01", chg, "D_CHB1", 85.0, false, true, ""));
        List<JsonNode> park = parkOrdersTo("AGV-B01");
        assertEquals(1, park.size(), "충전 끝나고 대기 시간 뒤 집으로");
        assertEquals(List.of("D_CHB1", "J1", "P1"), nodesOf(park.get(0)));
    }

    @Test
    void arrivingHomeWithLowBatteryGetsAChargeOrderAtOnce() throws Exception {
        idle("AGV-B01", "N_S1", 25.0);
        waitSeconds(10, () -> idle("AGV-B01", "N_S1", 25.0));
        String park = parkOrdersTo("AGV-B01").get(0).get("orderId").asString();
        state("AGV-B01", park, "J1", 19.0, true, false, ""); // 가는 중 배터리가 기준 아래로 줄었다
        assertTrue(chargeOrdersTo("AGV-B01").isEmpty(), "달리는 동안은 충전 order 를 내지 않는다(가정: 복귀를 끊지 않음)");

        state("AGV-B01", park, "P1", 19.0, false, true, ""); // 집 도착, 기준(20%) 아래 — 시계는 그대로
        List<JsonNode> chg = chargeOrdersTo("AGV-B01");
        assertEquals(1, chg.size(), "대기 시간 없이 바로 충전 order");
        assertEquals("P1", nodesOf(chg.get(0)).get(0));
        assertEquals(1, parkOrdersTo("AGV-B01").size(), "복귀 order 는 그대로 하나");
    }

    // ---- 5. 복귀 중 새 작업: 취소 뒤 배정 ----
    @Test
    void returningAgvIsCancelledForANewTaskAndThenGetsIt() throws Exception {
        idle("AGV-B01", "N_S1");
        waitSeconds(10, () -> idle("AGV-B01", "N_S1"));
        String park = parkOrdersTo("AGV-B01").get(0).get("orderId").asString();
        state("AGV-B01", park, "J2", 80.0, true, false, ""); // 집으로 가는 중

        oneCarArrivesAtBf(); // 쉬는 차체 AGV 가 없다(B02·B03 은 보고한 적 없음)
        Task task = board.task("PLAN-1-1-1-L1").orElseThrow();
        assertEquals(null, task.agvId(), "취소가 끝나기 전에는 배정하지 않는다");
        List<JsonNode> ia = instantActionsTo("AGV-B01");
        assertEquals(1, ia.size(), "복귀 order 에 cancelOrder 하나");
        JsonNode cancel = ia.get(0).get("actions").get(0);
        assertEquals("cancelOrder", cancel.get("actionType").asString());

        state("AGV-B01", park, "J2", 80.0, true, false, ""); // 같은 판단 다시: 취소를 또 보내지 않는다
        handler.tick();
        assertEquals(1, instantActionsTo("AGV-B01").size());

        String done = "{\"actionId\":\"" + cancel.get("actionId").asString()
                + "\",\"actionType\":\"cancelOrder\",\"actionStatus\":\"FINISHED\"}";
        state("AGV-B01", park, "J1", 80.0, false, true, done); // 다음 노드에서 멈췄다
        Task after = board.task("PLAN-1-1-1-L1").orElseThrow();
        assertEquals("AGV-B01", after.agvId(), "취소 뒤 그 AGV 에 배정");
        List<JsonNode> all = ordersTo("AGV-B01");
        assertEquals("PLAN-1-1-1-L1", all.get(all.size() - 1).get("orderId").asString(), "task order 가 나갔다");
        assertEquals("J1", nodesOf(all.get(all.size() - 1)).get(0), "멈춘 노드에서 출발");
        assertEquals(1, parkOrdersTo("AGV-B01").size(), "복귀 order 를 다시 내지 않는다");
    }

    @Test
    void agvJustSentHomeIsNotGivenATaskOrderDirectlyButCancelledFirst() throws Exception {
        // 복귀 order 를 보냈지만 아직 출발 전(멈춤, orderId 도 이전 것)이라 쉬는 AGV 처럼 보이는 순간.
        // 바로 task order 를 보내면 AGV 가 복귀 order 를 먼저 받았을 때 "진행 중 다른 주문"으로 거절한다(시뮬레이터 동작).
        idle("AGV-B01", "N_S1");
        waitSeconds(10, () -> idle("AGV-B01", "N_S1"));
        String park = parkOrdersTo("AGV-B01").get(0).get("orderId").asString();
        idle("AGV-B01", "N_S1");

        oneCarArrivesAtBf();
        assertEquals(null, board.task("PLAN-1-1-1-L1").orElseThrow().agvId(), "복귀 order 가 열린 AGV 에 바로 주지 않는다");
        assertEquals(1, ordersTo("AGV-B01").size(), "task order 를 보내지 않았다");
        List<JsonNode> ia = instantActionsTo("AGV-B01");
        assertEquals(1, ia.size(), "복귀 order 를 먼저 취소한다");

        String done = "{\"actionId\":\"" + ia.get(0).get("actions").get(0).get("actionId").asString()
                + "\",\"actionType\":\"cancelOrder\",\"actionStatus\":\"FINISHED\"}";
        state("AGV-B01", park, "N_S1", 80.0, false, true, done); // 받자마자 취소됨(제자리)
        assertEquals("AGV-B01", board.task("PLAN-1-1-1-L1").orElseThrow().agvId(), "취소 뒤 배정");
    }

    @Test
    void idleAgvIsAssignedAndTheReturningOneKeepsGoingHome() throws Exception {
        idle("AGV-B01", "N_S1");
        idle("AGV-B02", "P2"); // 집에 있는 쉬는 AGV
        waitSeconds(10, () -> { idle("AGV-B01", "N_S1"); idle("AGV-B02", "P2"); });
        String park = parkOrdersTo("AGV-B01").get(0).get("orderId").asString();
        state("AGV-B01", park, "J2", 80.0, true, false, "");

        oneCarArrivesAtBf();
        assertEquals("AGV-B02", board.task("PLAN-1-1-1-L1").orElseThrow().agvId(), "쉬는 AGV 가 맡는다(가정)");
        assertTrue(instantActionsTo("AGV-B01").isEmpty(), "복귀 중 AGV 는 취소하지 않는다");
    }

    // ---- 6. 같은 판단 두 번에 주문 한 번 ----
    @Test
    void sameJudgementTwiceSendsOneOrder() throws Exception {
        idle("AGV-B01", "N_S1");
        waitSeconds(10, () -> idle("AGV-B01", "N_S1"));
        idle("AGV-B01", "N_S1"); // 아직 order 를 받기 전(orderId 가 이전 것)
        handler.tick();
        handler.tick();
        waitSeconds(5, () -> idle("AGV-B01", "N_S1"));
        assertEquals(1, parkOrdersTo("AGV-B01").size());
        String park = parkOrdersTo("AGV-B01").get(0).get("orderId").asString();
        waitSeconds(20, () -> state("AGV-B01", park, "J2", 80.0, true, false, "")); // 가는 중
        state("AGV-B01", park, "P1", 80.0, false, true, ""); // 도착
        waitSeconds(30, () -> state("AGV-B01", park, "P1", 80.0, false, true, ""));
        assertEquals(1, parkOrdersTo("AGV-B01").size(), "도착 뒤에도 다시 내지 않는다");
    }

    @Test
    void orderThatEndsAwayFromHomeIsJudgedAgainAfterTheWait() throws Exception {
        idle("AGV-B01", "N_S1");
        waitSeconds(10, () -> idle("AGV-B01", "N_S1"));
        String park = parkOrdersTo("AGV-B01").get(0).get("orderId").asString();
        state("AGV-B01", park, "J2", 80.0, false, true, ""); // 집이 아닌 곳에서 order 가 끝났다(취소 등)
        waitSeconds(9, () -> state("AGV-B01", park, "J2", 80.0, false, true, ""));
        assertEquals(1, parkOrdersTo("AGV-B01").size());
        waitSeconds(1, () -> state("AGV-B01", park, "J2", 80.0, false, true, ""));
        assertEquals(2, parkOrdersTo("AGV-B01").size(), "대기 시간 뒤 다시 보낸다");
        assertEquals(List.of("J2", "J1", "P1"), nodesOf(parkOrdersTo("AGV-B01").get(1)));
    }

    // ---- 7. 충전·키트 공급·재배정과 겹치지 않게 ----
    @Test
    void agvWithATaskIsNotSentHome() throws Exception {
        idle("AGV-B01", "J1");
        oneCarArrivesAtBf();
        Task t = board.task("PLAN-1-1-1-L1").orElseThrow();
        assertEquals("AGV-B01", t.agvId());
        waitSeconds(30, () -> state("AGV-B01", t.taskId(), "N_BF", 80.0, false, false, "")); // 싣는 중(멈춤)
        assertTrue(parkOrdersTo("AGV-B01").isEmpty());
    }

    @Test
    void partsAgvOnAKitSupplyTaskIsNotSentHome() throws Exception {
        idle("AGV-P01", "PX");
        bus.publish(Topics.equipEvent("S2-EQ1"),
                KitEventHandlerTest.consumed("m" + (msg++), "2026-11-16T10:00:00+09:00", "S2-EQ1", "KIT-S2", 3));
        Task kit = board.tasks().stream().filter(x -> x.type() == TaskType.KIT_SUPPLY).findFirst().orElseThrow();
        assertEquals("AGV-P01", kit.agvId());
        waitSeconds(30, () -> state("AGV-P01", kit.taskId(), "PX", 80.0, false, false, "")); // 키트 싣는 중
        assertTrue(parkOrdersTo("AGV-P01").isEmpty());
    }

    @Test
    void partsAgvGoesToItsOwnHomeOnThePartsNetwork() throws Exception {
        idle("AGV-P01", "PX");
        waitSeconds(10, () -> idle("AGV-P01", "PX"));
        assertEquals(List.of("PX", "PY", "PZ"), nodesOf(parkOrdersTo("AGV-P01").get(0)));
    }

    @Test
    void quarantinedAgvIsNotSentHome() throws Exception {
        idle("AGV-B01", "N_S1");
        fleet.quarantine("AGV-B01"); // 재배정 정리 중(끊김 복귀·진행 없음)
        waitSeconds(30, () -> idle("AGV-B01", "N_S1"));
        assertTrue(ordersTo("AGV-B01").isEmpty());
    }

    @Test
    void lostAgvIsNotSentHome() throws Exception {
        idle("AGV-B01", "N_S1");
        idle("AGV-B02", "P2");
        waitSeconds(30, () -> idle("AGV-B02", "P2")); // B01 은 보고가 끊긴다(5초 뒤 LOST)
        assertTrue(ordersTo("AGV-B01").isEmpty());
    }

    @Test
    void agvWithAnErrorIsNotSentHome() throws Exception {
        Runnable err = () -> bus.publish(Topics.agvState("AGV-B01"), "{\"orderId\":\"\",\"lastNodeId\":\"N_S1\","
                + "\"driving\":false,\"loads\":[],\"batteryState\":{\"batteryCharge\":80.0},"
                + "\"errors\":[{\"errorType\":\"x\"}],\"nodeStates\":[],\"edgeStates\":[],\"actionStates\":[]}");
        err.run();
        waitSeconds(30, err);
        assertTrue(ordersTo("AGV-B01").isEmpty());
    }

    // ---- 8. 켜지 않으면 지금과 같다 ----
    @Test
    void parkReturnIsOffWhenNotEnabled() throws Exception {
        build(false);
        idle("AGV-B01", "N_S1");
        waitSeconds(60, () -> idle("AGV-B01", "N_S1"));
        assertTrue(ordersTo("AGV-B01").isEmpty());
    }

    // ---- #139(점유) 합친 뒤: 점유·복귀 켜기/끄기 조합 ----
    List<JsonNode> allParkOrders() throws Exception {
        List<JsonNode> out = new ArrayList<>();
        for (String p : bus.publishedTo(ORDER_FILTER)) {
            JsonNode n = JSON.readTree(p);
            if (n.get("orderId").asString().startsWith("PARK-")) {
                out.add(n);
            }
        }
        return out;
    }

    @Test
    void 점유_꺼짐_복귀_꺼짐이면_PARK_order가_한_번도_나가지_않는다_main과_같음() throws Exception {
        build(false);
        handler.setParking(this::pathHome); // 경로 계획이 붙어 있어도(점유를 켤 때 쓰는 것) 점유가 꺼져 있으면 치우지 않는다
        idle("AGV-B01", "N_S1");
        idle("AGV-B02", "J1"); // 집이 아닌 길목
        oneCarArrivesAtBf();
        waitSeconds(60, () -> { idle("AGV-B01", "N_S1"); idle("AGV-B02", "J1"); });
        assertTrue(allParkOrders().isEmpty(), "PARK order 없음: " + allParkOrders());
    }

    @Test
    void 점유_꺼짐_복귀_켜짐이면_치우기는_하지_않고_대기_시간_복귀만_한다() throws Exception {
        handler.setParking(this::pathHome); // 치우기 경로가 있어도 점유가 꺼져 있으면 evictIdleBlockers 는 아무것도 안 한다
        idle("AGV-B01", "P1");
        idle("AGV-B02", "J2"); // 집(P2)이 아닌 곳
        oneCarArrivesAtBf();
        assertEquals("AGV-B01", board.task("PLAN-1-1-1-L1").orElseThrow().agvId());
        String task = board.task("PLAN-1-1-1-L1").orElseThrow().taskId();
        waitSeconds(9, () -> { state("AGV-B01", task, "N_BF", 80.0, false, false, ""); idle("AGV-B02", "J2"); });
        assertTrue(allParkOrders().isEmpty(), "대기 시간 전: 바로 보내는 치우기는 없다");
        waitSeconds(1, () -> { state("AGV-B01", task, "N_BF", 80.0, false, false, ""); idle("AGV-B02", "J2"); });
        assertEquals(1, allParkOrders().size(), "대기 시간 뒤 복귀 하나");
        assertEquals("AGV-B02", allParkOrders().get(0).get("serialNumber").asString());
    }
}
