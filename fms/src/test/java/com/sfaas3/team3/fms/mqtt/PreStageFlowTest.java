package com.sfaas3.team3.fms.mqtt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sfaas3.team3.fms.TestWorld.MutableClock;
import com.sfaas3.team3.fms.cell.domain.CellSelector;
import com.sfaas3.team3.fms.cell.domain.CellSelector.CellStatus;
import com.sfaas3.team3.fms.charge.domain.ChargeManager;
import com.sfaas3.team3.fms.charge.domain.ChargeRouting;
import com.sfaas3.team3.fms.charge.domain.ChargeSettings;
import com.sfaas3.team3.fms.charge.domain.ChargeSettings.Charger;
import com.sfaas3.team3.fms.dispatch.domain.Dispatcher;
import com.sfaas3.team3.fms.fleet.domain.FleetRegistry;
import com.sfaas3.team3.fms.masterdata.domain.Graph;
import com.sfaas3.team3.fms.masterdata.domain.MasterData;
import com.sfaas3.team3.fms.masterdata.domain.MasterData.AgvProfile;
import com.sfaas3.team3.fms.masterdata.domain.MasterData.AgvType;
import com.sfaas3.team3.fms.masterdata.domain.MasterData.SpecRule;
import com.sfaas3.team3.fms.masterdata.domain.MasterData.Station;
import com.sfaas3.team3.fms.park.domain.ParkPolicy;
import com.sfaas3.team3.fms.park.domain.PreStagePolicy;
import com.sfaas3.team3.fms.park.domain.PreStageRoutes;
import com.sfaas3.team3.fms.route.domain.Route;
import com.sfaas3.team3.fms.route.domain.RouteException;
import com.sfaas3.team3.fms.route.domain.RouteFinder;
import com.sfaas3.team3.fms.task.domain.Task;
import com.sfaas3.team3.fms.task.domain.TaskBoard;
import com.sfaas3.team3.fms.task.domain.TaskStatus;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * T3-ZZZ: 셀 작업이 끝나기 직전에 쉬는 차체 AGV 를 그 셀 도킹으로 미리 보낸다(PARK-STAGE order).
 *
 * <pre>
 *  차체(양방향, 속도 1 m/s):
 *    P1 -10-+           V_S1 -10- V_S4 -10- N_Q1
 *    P2 -2--+- J1 -26- /  |4        |4
 *    P3 -5--+   |4  |3    D_S1      D_S4
 *             N_BF D_CHB1
 *  home: B01=P1, B02=P2, B03=P3.  D_S1 까지: P1 40, P2 32, P3 35 m
 *  S1 사이클 100초, 여유 10초, 제한 시간 60초 → B02 를 보내는 때 = START + 100 − 32 − 10 = START + 58
 * </pre>
 */
class PreStageFlowTest {
    static final JsonMapper JSON = JsonMapper.builder().build();
    static final String ORDER_FILTER = "uagv/v2/ontrack/+/order";
    static final Map<String, String> HOMES = Map.of("AGV-B01", "P1", "AGV-B02", "P2", "AGV-B03", "P3");
    static final String L1 = "PLAN-1-1-1-L1";
    static final String L2 = "PLAN-1-1-1-L2";
    static final String TWO_CAR_PLAN = "{\"msg_id\":\"m2\",\"ts\":\"2026-11-22T10:00:00+09:00\",\"plan_id\":\"PLAN-1\","
            + "\"version\":1,\"items\":[{\"seq\":1,\"spec\":\"CARGO\",\"qty\":2,\"planned_start\":null,\"priority\":0}]}";

    MutableClock clock;
    InMemoryMessageBus bus;
    FmsMqttHandler handler;
    TaskBoard board;
    FleetRegistry fleet;
    RouteFinder routes;
    MasterData md;
    PreStagePolicy policy;
    Instant started;

    void build(boolean parkOn, boolean preStageOn) {
        clock = new MutableClock(Instant.parse("2026-11-22T01:00:00Z"));
        Graph g = Graph.builder()
                .addBidirectional("P1", "J1", 10, "BODY").addBidirectional("P2", "J1", 2, "BODY")
                .addBidirectional("P3", "J1", 5, "BODY").addBidirectional("N_BF", "J1", 4, "BODY")
                .addBidirectional("J1", "D_CHB1", 3, "BODY")
                .addBidirectional("J1", "V_S1", 26, "BODY").addBidirectional("V_S1", "D_S1", 4, "BODY")
                .addBidirectional("V_S1", "V_S4", 10, "BODY").addBidirectional("V_S4", "D_S4", 4, "BODY")
                .addBidirectional("V_S4", "N_Q1", 10, "BODY")
                .build();
        Map<String, Station> stations = new LinkedHashMap<>();
        stations.put("BF", new Station("BF", "N_BF"));
        stations.put("S1", new Station("S1", "D_S1"));
        stations.put("S4", new Station("S4", "D_S4"));
        stations.put("Q1", new Station("Q1", "N_Q1"));
        stations.put("ST-CHB-1", new Station("ST-CHB-1", "D_CHB1"));
        Map<String, AgvProfile> agvs = new LinkedHashMap<>();
        for (String id : List.of("AGV-B01", "AGV-B02", "AGV-B03")) {
            agvs.put(id, new AgvProfile(id, AgvType.BODY, "BODY"));
        }
        md = new MasterData(g, stations, agvs, Map.of("CARGO", new SpecRule("CARGO", "S1", "S4")),
                new MasterData.Settings(Duration.ofSeconds(5), "BF", "Q1", 1.0, 1.0));
        board = new TaskBoard(clock, "BF", "Q1", md::nodeOfStation, spec -> true);
        fleet = new FleetRegistry(clock, Duration.ofSeconds(5), agvs.keySet());
        routes = new RouteFinder(g);
        Dispatcher dispatcher = new Dispatcher(md, routes, new CellSelector());
        ChargeSettings chargeSettings = new ChargeSettings(20, 80, List.of(new Charger("ST-CHB-1", "CH-B")));
        ChargeManager charge = new ChargeManager(chargeSettings,
                Map.of("AGV-B01", "CH-B", "AGV-B02", "CH-B", "AGV-B03", "CH-B"));
        bus = new InMemoryMessageBus();
        handler = new FmsMqttHandler(bus, board, fleet, dispatcher, VdaOrderBuilder.defaults(clock),
                new FmsMessages(clock), id -> new CellStatus(id, false, false));
        handler.enableCharge(charge, new ChargeRouting(md, routes, fleet, chargeSettings));
        // 런타임(FmsRuntime)과 같은 배차 제외: 충전 대상 + PARK order 가 열린 AGV
        dispatcher.excludeWhen(id -> charge.excludedFromAssignment(id) || handler.parkOrderOpen(id));
        Map<String, AgvType> types = new LinkedHashMap<>();
        md.agvs().forEach((id, p) -> types.put(id, p.type()));
        if (parkOn) {
            handler.enablePark(new ParkPolicy(Duration.ofSeconds(10), HOMES, types), this::pathHome);
        }
        if (preStageOn) {
            policy = new PreStagePolicy(
                    new PreStagePolicy.Settings(true, Duration.ofSeconds(10), Duration.ofSeconds(60)),
                    md.settings().emptySpeedMps(), Map.of("S1", Duration.ofSeconds(100)), Map.of("CARGO", "S1"),
                    types);
            handler.enablePreStage(policy, new PreStageRoutes() {
                @Override
                public Optional<Route> find(String agvId, String from, String to) {
                    try {
                        return Optional.of(routes.find(from, to, md.agvs().get(agvId).network()));
                    } catch (RouteException e) {
                        return Optional.empty();
                    }
                }

                @Override
                public Optional<String> dockOf(String cellId) {
                    return md.nodeOfStation(cellId);
                }
            });
        }
        handler.start();
    }

    Optional<List<String>> pathHome(String agv, String from) {
        try {
            return Optional.of(routes.find(from, HOMES.get(agv), "BODY").nodePath());
        } catch (RouteException e) {
            return Optional.empty();
        }
    }

    // ---- 도우미 ----
    void state(String agv, String orderId, String node, double battery, boolean driving, boolean routeEmpty,
            String errors, String actions) {
        bus.publish(Topics.agvState(agv), "{\"orderId\":\"" + orderId + "\",\"lastNodeId\":\"" + node
                + "\",\"driving\":" + driving + ",\"loads\":[],\"batteryState\":{\"batteryCharge\":" + battery
                + "},\"errors\":[" + errors + "],\"nodeStates\":" + (routeEmpty ? "[]" : "[{\"nodeId\":\"x\"}]")
                + ",\"edgeStates\":" + (routeEmpty ? "[]" : "[{}]") + ",\"actionStates\":[" + actions + "]}");
    }

    void state(String agv, String orderId, String node, boolean driving, boolean routeEmpty) {
        state(agv, orderId, node, 80.0, driving, routeEmpty, "", "");
    }

    void idle(String agv, String node) {
        state(agv, "", node, false, true);
    }

    void idleAtHome() {
        idle("AGV-B01", "P1");
        idle("AGV-B02", "P2");
        idle("AGV-B03", "P3");
    }

    void waitSeconds(int seconds, Runnable keepAlive) {
        for (int i = 0; i < seconds; i++) {
            clock.advance(Duration.ofSeconds(1));
            keepAlive.run();
            handler.tick();
        }
    }

    List<JsonNode> orders() throws Exception {
        List<JsonNode> out = new ArrayList<>();
        for (String p : bus.publishedTo(ORDER_FILTER)) {
            out.add(JSON.readTree(p));
        }
        return out;
    }

    List<JsonNode> ordersTo(String agv) throws Exception {
        return orders().stream().filter(o -> agv.equals(o.get("serialNumber").asString())).toList();
    }

    List<JsonNode> stageOrders() throws Exception {
        return orders().stream().filter(o -> o.get("orderId").asString().startsWith("PARK-STAGE-")).toList();
    }

    List<JsonNode> homeParkOrdersTo(String agv) throws Exception {
        return ordersTo(agv).stream().filter(o -> o.get("orderId").asString().startsWith("PARK-")
                && !o.get("orderId").asString().startsWith("PARK-STAGE-")).toList();
    }

    List<JsonNode> instantActionsTo(String agv) throws Exception {
        List<JsonNode> out = new ArrayList<>();
        for (String p : bus.publishedTo(Topics.agvInstantActions(agv))) {
            out.add(JSON.readTree(p));
        }
        return out;
    }

    JsonNode lastAssignment() throws Exception {
        List<String> all = bus.publishedTo(Topics.FMS_ASSIGNMENT);
        return JSON.readTree(all.get(all.size() - 1));
    }

    static List<String> nodesOf(JsonNode order) {
        List<String> nodes = new ArrayList<>();
        order.get("nodes").forEach(n -> nodes.add(n.get("nodeId").asString()));
        return nodes;
    }

    Task task(String id) {
        return board.task(id).orElseThrow();
    }

    /** leg 1 을 order 대로 끝낸다(home → BF → S1 도킹). 끝나면 home 으로 돌아가 있다고 보고한다. */
    void deliverLeg1(String agv, String taskId) {
        deliverLeg1(agv, taskId, true);
    }

    /** @param leaveDock true 면 끝난 뒤 home 에 있다고 보고해 도킹을 비운다(대기 자리 복귀가 했다고 본다) */
    void deliverLeg1(String agv, String taskId, boolean leaveDock) {
        String home = HOMES.get(agv);
        state(agv, taskId, home, true, false);
        state(agv, taskId, "N_BF", false, false);
        state(agv, taskId, "N_BF", true, false);
        state(agv, taskId, "D_S1", false, false);
        state(agv, taskId, "D_S1", false, true);
        assertEquals(TaskStatus.COMPLETED, task(taskId).status());
        if (leaveDock) {
            idle(agv, home);
        }
    }

    static String stepEvent(String msgId, String vehicle, String stepId, String phase, String result) {
        return "{\"msg_id\":\"" + msgId + "\",\"ts\":\"2026-11-22T10:00:00+09:00\",\"event_type\":\"STEP\",\"body_no\":\""
                + vehicle + "\",\"step_id\":\"" + stepId + "\",\"phase\":\"" + phase + "\",\"result\":"
                + (result == null ? "null" : "\"" + result + "\"") + ",\"ng_code\":null}";
    }

    /** 차 V1(CARGO)이 BF 에 와서 B02 가 S1 까지 운반했고, S1 이 일을 시작했다(START). 모두 home 에서 쉰다. */
    void firstCarStartsInS1(String plan) {
        idleAtHome();
        bus.publish(Topics.PLAN_RELEASED, plan);
        handler.onBodyRegistered("PLAN-1", 1, "V1");
        handler.onStep("V1", "BF", "ARRIVE", null);
        assertEquals("AGV-B02", task(L1).agvId(), "BF 에 가장 가까운 B02 가 leg 1");
        deliverLeg1("AGV-B02", L1);
        idleAtHome();
        started = clock.instant();
        handler.onStep("V1", "S1", "START", null);
    }

    /** START + 58초에 B02 에게 PARK-STAGE order 가 나간다. 그 orderId. */
    String stageB02() throws Exception {
        waitSeconds(58, this::idleAtHome);
        List<JsonNode> st = stageOrders();
        assertEquals(1, st.size());
        return st.get(0).get("orderId").asString();
    }

    // ---- 1. 정상: 정해진 시각에 도킹으로 → END+OK → leg 2 가 그 AGV, 픽업 거리 0 ----
    @Test
    void startStagesTheFastestAgvAtTheRightTimeAndLeg2GoesToItWithZeroPickup() throws Exception {
        build(true, true);
        firstCarStartsInS1(FmsMqttHandlerTest.ONE_CAR_PLAN);
        int assignmentsBefore = bus.publishedTo(Topics.FMS_ASSIGNMENT).size();

        waitSeconds(57, this::idleAtHome);
        assertEquals(List.of(), stageOrders(), "START + 57초: 아직(100 − 32 − 10 = 58)");
        waitSeconds(1, this::idleAtHome);
        List<JsonNode> st = stageOrders();
        assertEquals(1, st.size(), "선행 대기 order 하나");
        JsonNode o = st.get(0);
        assertEquals("AGV-B02", o.get("serialNumber").asString(), "도킹에 가장 빨리 닿는 B02(32 m)");
        String sid = o.get("orderId").asString();
        assertTrue(sid.startsWith("PARK-STAGE-S1-AGV-B02-"), "OnTrack 이 보는 PARK- 접두어 유지: " + sid);
        assertEquals(List.of("P2", "J1", "V_S1", "D_S1"), nodesOf(o), "기다리는 자리는 도킹 곁가지 끝");
        assertEquals(assignmentsBefore, bus.publishedTo(Topics.FMS_ASSIGNMENT).size(), "fms/assignment 를 내지 않는다");

        state("AGV-B02", sid, "J1", true, false);
        state("AGV-B02", sid, "D_S1", false, true); // 도킹 도착
        waitSeconds(42, () -> {
            idle("AGV-B01", "P1");
            idle("AGV-B03", "P3");
            state("AGV-B02", sid, "D_S1", false, true);
        });
        assertEquals(List.of(), homeParkOrdersTo("AGV-B02"), "선행 대기 중에는 대기 자리로 돌아가지 않는다");
        assertEquals(1, stageOrders().size(), "한 셀에 두 대를 보내지 않는다");

        handler.onStep("V1", "S1", "END", "OK");
        assertEquals("AGV-B02", task(L2).agvId(), "leg 2 는 도킹에서 기다린 B02");
        JsonNode a = lastAssignment();
        assertEquals(L2, a.get("task_id").asString());
        assertEquals(0.0, a.get("pickup_distance_m").asDouble(), 1e-9, "픽업까지 거리 0");
        List<JsonNode> b02 = ordersTo("AGV-B02");
        JsonNode leg2 = b02.get(b02.size() - 1);
        assertEquals(L2, leg2.get("orderId").asString());
        assertEquals("D_S1", nodesOf(leg2).get(0), "도킹에서 바로 출발");
        assertFalse(policy.isStaged("AGV-B02"), "leg 2 를 받았으니 선행 대기는 끝");
    }

    // ---- 2. 가는 중에 END+OK: 다른 AGV 가 아니라 그 AGV 가 도착 즉시 leg 2 ----
    @Test
    void endOkBeforeArrivalWaitsForTheStagedAgvInsteadOfGivingLeg2ToAnother() throws Exception {
        build(true, true);
        firstCarStartsInS1(FmsMqttHandlerTest.ONE_CAR_PLAN);
        String sid = stageB02();
        Runnable enRoute = () -> {
            idle("AGV-B01", "P1");
            idle("AGV-B03", "P3");
            state("AGV-B02", sid, "J1", true, false);
        };
        waitSeconds(42, enRoute); // START + 100

        handler.onStep("V1", "S1", "END", "OK");
        assertNull(task(L2).agvId(), "B01·B03 이 쉬고 있어도 주지 않는다");
        waitSeconds(1, enRoute);
        assertNull(task(L2).agvId());
        assertTrue(ordersTo("AGV-B01").isEmpty() && ordersTo("AGV-B03").isEmpty(), "다른 AGV 에 order 없음");
        assertEquals(List.of(), instantActionsTo("AGV-B02"), "가는 중인 AGV 를 멈추지 않는다(순환로 위 정차 없음)");

        state("AGV-B02", sid, "D_S1", false, true); // 도착
        assertEquals("AGV-B02", task(L2).agvId(), "도착 즉시 그 AGV 가 leg 2");
        assertEquals(0.0, lastAssignment().get("pickup_distance_m").asDouble(), 1e-9);
    }

    // ---- 3. 가는 중에 통신이 끊기면 잡아 둔 것이 풀리고 다른 AGV ----
    @Test
    void whenTheStagedAgvLosesItsLinkLeg2GoesToAnotherAgv() throws Exception {
        build(true, true);
        firstCarStartsInS1(FmsMqttHandlerTest.ONE_CAR_PLAN);
        String sid = stageB02();
        waitSeconds(42, () -> {
            idle("AGV-B01", "P1");
            idle("AGV-B03", "P3");
            state("AGV-B02", sid, "J1", true, false);
        });
        handler.onStep("V1", "S1", "END", "OK");
        assertNull(task(L2).agvId());

        waitSeconds(6, () -> { // B02 보고가 끊긴다(통신 끊김 판정 5초)
            idle("AGV-B01", "P1");
            idle("AGV-B03", "P3");
        });
        assertEquals("AGV-B03", task(L2).agvId(), "남은 쉬는 AGV 중 가장 가까운 B03(35 m)");
        assertFalse(policy.isStaged("AGV-B02"));
    }

    // ---- 4. order 가 거절되면 잡아 둔 것이 풀리고 다른 AGV ----
    @Test
    void whenTheStageOrderIsRejectedLeg2GoesToAnotherAgv() throws Exception {
        build(true, true);
        firstCarStartsInS1(FmsMqttHandlerTest.ONE_CAR_PLAN);
        stageB02(); // B02 는 아직 order 를 받지 않은 채 home 에 있다
        waitSeconds(42, this::idleAtHome);
        handler.onStep("V1", "S1", "END", "OK");
        assertNull(task(L2).agvId(), "PARK order 가 열린 동안은 잡아 둔다");

        state("AGV-B02", "", "P2", 80.0, false, true, "{\"errorType\":\"orderError\",\"errorLevel\":\"WARNING\"}", "");
        assertEquals("AGV-B03", task(L2).agvId(), "거절 → 잡아 둔 것을 풀고 B03");
        assertFalse(policy.isStaged("AGV-B02"));
    }

    // ---- 5. 시간 한도(예상 도착 + 제한 시간)가 지나면 풀린다 ----
    @Test
    void whenTheStagedAgvDoesNotArriveInTimeTheHoldIsReleased() throws Exception {
        build(true, true);
        firstCarStartsInS1(FmsMqttHandlerTest.ONE_CAR_PLAN);
        String sid = stageB02(); // START + 58 에 보냄, 이동 32초 → 예상 도착 +90, 한도 +150
        Runnable stuck = () -> {
            idle("AGV-B01", "P1");
            idle("AGV-B03", "P3");
            state("AGV-B02", sid, "J1", true, false);
        };
        waitSeconds(42, stuck); // +100
        handler.onStep("V1", "S1", "END", "OK");
        waitSeconds(50, stuck); // +150
        assertNull(task(L2).agvId(), "한도까지는 기다린다");
        waitSeconds(1, stuck); // +151
        assertEquals("AGV-B03", task(L2).agvId(), "한도가 지나면 기존 규칙대로 다른 AGV");
    }

    // ---- 6. BF task 가 기다리는데 쉬는 AGV 가 없으면 가는 중인 선행 대기 AGV 를 멈춰 쓴다(복귀 꺼짐에서도) ----
    @Test
    void anEnRouteStagedAgvIsStoppedAndUsedWhenABfTaskHasNoIdleAgv() throws Exception {
        build(false, true);
        idle("AGV-B02", "P2"); // B02 한 대만 보고한다
        bus.publish(Topics.PLAN_RELEASED, TWO_CAR_PLAN);
        handler.onBodyRegistered("PLAN-1", 1, "V1");
        handler.onStep("V1", "BF", "ARRIVE", null);
        deliverLeg1("AGV-B02", L1);
        handler.onStep("V1", "S1", "START", null);
        waitSeconds(58, () -> idle("AGV-B02", "P2"));
        String sid = stageOrders().get(0).get("orderId").asString();
        state("AGV-B02", sid, "J1", true, false); // 도킹으로 가는 중

        handler.onBodyRegistered("PLAN-1", 1, "V2");
        handler.onStep("V2", "BF", "ARRIVE", null); // S1 은 예약 → S4. 쉬는 AGV 없음
        String l1b = "PLAN-1-1-2-L1";
        assertNull(task(l1b).agvId());
        List<JsonNode> ia = instantActionsTo("AGV-B02");
        assertEquals(1, ia.size(), "선행 대기 order 에 cancelOrder");
        JsonNode cancel = ia.get(0).get("actions").get(0);
        assertEquals("cancelOrder", cancel.get("actionType").asString());

        String done = "{\"actionId\":\"" + cancel.get("actionId").asString()
                + "\",\"actionType\":\"cancelOrder\",\"actionStatus\":\"FINISHED\"}";
        state("AGV-B02", sid, "V_S1", 80.0, false, true, "", done); // 취소 끝, 다음 노드에서 멈춤
        assertEquals("AGV-B02", task(l1b).agvId(), "멈춘 선행 대기 AGV 가 BF task 를 맡는다");
        assertFalse(policy.isStaged("AGV-B02"));
    }

    // ---- 7. 꺼짐이면 order 가 하나도 나가지 않는다 ----
    @Test
    void offSendsNoStageOrderAndLeg2GoesToTheNearestAgvAsBefore() throws Exception {
        build(true, false);
        firstCarStartsInS1(FmsMqttHandlerTest.ONE_CAR_PLAN);
        waitSeconds(100, this::idleAtHome);
        assertEquals(List.of(), stageOrders());
        handler.onStep("V1", "S1", "END", "OK");
        assertEquals("AGV-B02", task(L2).agvId(), "지금처럼 home 에서 가장 가까운 B02");
        assertEquals(32.0, lastAssignment().get("pickup_distance_m").asDouble(), 1e-9);
        assertTrue(orders().stream().noneMatch(o -> o.get("orderId").asString().startsWith("PARK-")),
                "모두 home 에 있으니 PARK order 도 없다");
    }

    // ---- 8. 제한 시간이 지나면 풀리고 대기 자리로 돌아간다 ----
    @Test
    void afterTheWorkTimeoutTheStagedAgvGoesHome() throws Exception {
        build(true, true);
        firstCarStartsInS1(FmsMqttHandlerTest.ONE_CAR_PLAN);
        String sid = stageB02();
        state("AGV-B02", sid, "D_S1", false, true); // 도착
        Runnable atDock = () -> {
            idle("AGV-B01", "P1");
            idle("AGV-B03", "P3");
            state("AGV-B02", sid, "D_S1", false, true);
        };
        waitSeconds(102, atDock); // START + 160 = 예상 끝 100 + 60: 아직 선행 대기
        assertTrue(policy.isStaged("AGV-B02"));
        assertEquals(List.of(), homeParkOrdersTo("AGV-B02"));
        waitSeconds(1, atDock); // +161: 풀린다
        assertFalse(policy.isStaged("AGV-B02"));
        waitSeconds(10, atDock); // 대기 자리 복귀 대기 시간 10초
        List<JsonNode> home = homeParkOrdersTo("AGV-B02");
        assertEquals(1, home.size(), "풀린 뒤에는 기존 규칙대로 대기 자리로");
        assertEquals("P2", nodesOf(home.get(0)).get(nodesOf(home.get(0)).size() - 1));
    }

    // ---- 10. 같은 START 가 두 번 와도(같은 msg_id·다른 msg_id) order 는 하나, 시각은 처음 START 기준 ----
    @Test
    void theSameStartTwiceOverMqttGivesOneStageOrderTimedFromTheFirstStart() throws Exception {
        build(true, true);
        idleAtHome();
        bus.publish(Topics.PLAN_RELEASED, FmsMqttHandlerTest.ONE_CAR_PLAN);
        handler.onBodyRegistered("PLAN-1", 1, "V1");
        handler.onStep("V1", "BF", "ARRIVE", null);
        deliverLeg1("AGV-B02", L1);
        idleAtHome();
        bus.publish(Topics.VEHICLE_EVENT, stepEvent("s-1", "V1", "S1", "START", null));
        bus.publish(Topics.VEHICLE_EVENT, stepEvent("s-1", "V1", "S1", "START", null)); // 같은 msg_id: 중복 제거
        waitSeconds(5, this::idleAtHome);
        bus.publish(Topics.VEHICLE_EVENT, stepEvent("s-2", "V1", "S1", "START", null)); // END 없이 또: 재전송
        waitSeconds(52, this::idleAtHome); // 처음 START + 57
        assertEquals(List.of(), stageOrders());
        waitSeconds(1, this::idleAtHome); // + 58: 두 번째 START(+5) 기준이면 +63 이어야 한다
        assertEquals(1, stageOrders().size(), "처음 START 기준으로 한 번만");
        waitSeconds(10, this::idleAtHome);
        assertEquals(1, stageOrders().size(), "다시 보내지 않는다");
    }

    // ---- 11. 도킹이 차 있으면(운반한 AGV 가 아직 도킹에) 보내지 않고, 그 AGV 가 leg 2 를 받는다 ----
    @Test
    void whenTheDelivererStillStandsAtTheDockNoStageOrderIsSent() throws Exception {
        build(false, true); // 대기 자리 복귀 꺼짐: 운반한 B02 가 도킹에 그대로 있다
        idleAtHome();
        bus.publish(Topics.PLAN_RELEASED, FmsMqttHandlerTest.ONE_CAR_PLAN);
        handler.onBodyRegistered("PLAN-1", 1, "V1");
        handler.onStep("V1", "BF", "ARRIVE", null);
        deliverLeg1("AGV-B02", L1, false);
        handler.onStep("V1", "S1", "START", null);
        Runnable keep = () -> {
            idle("AGV-B01", "P1");
            idle("AGV-B03", "P3");
            state("AGV-B02", L1, "D_S1", false, true);
        };
        waitSeconds(100, keep);
        assertEquals(List.of(), stageOrders(), "도킹에 AGV 가 있으면 보내지 않는다");
        handler.onStep("V1", "S1", "END", "OK");
        assertEquals("AGV-B02", task(L2).agvId(), "도킹에 있던 B02 가 leg 2(기존 규칙)");
        assertEquals(0.0, lastAssignment().get("pickup_distance_m").asDouble(), 1e-9);
    }

    // ---- 12. 점유 켬: PARK-STAGE 도 점유 허가를 거치고, 도착하면 예약을 놓은 뒤 leg 2 허가를 받는다 ----
    @Test
    void withTrafficOnTheStageOrderNeedsAGrantAndArrivalReleasesBeforeLeg2() throws Exception {
        build(true, true);
        TrafficHandlerTest.Recording rec = new TrafficHandlerTest.Recording();
        handler.setTraffic(rec);
        firstCarStartsInS1(FmsMqttHandlerTest.ONE_CAR_PLAN);

        rec.grantedCount = 1; // 한 걸음도 못 나간다(PARK order 는 2 노드 이상 허가가 있어야 보낸다)
        waitSeconds(58, this::idleAtHome);
        assertEquals(List.of(), stageOrders(), "허가가 없으면 보내지 않는다");
        assertTrue(rec.calls.stream().anyMatch(c -> c.startsWith("request:AGV-B02:PARK-STAGE-S1-AGV-B02-")),
                "PARK-STAGE 도 점유 허가를 요청한다: " + rec.calls);
        assertFalse(policy.isStaged("AGV-B02"), "보내지 못했으면 기억하지 않는다");

        rec.grantedCount = -1;
        waitSeconds(1, this::idleAtHome);
        List<JsonNode> st = stageOrders();
        assertEquals(1, st.size(), "허가가 나면 다음 판단에서 보낸다");
        String sid = st.get(0).get("orderId").asString();
        Runnable enRoute = () -> {
            idle("AGV-B01", "P1");
            idle("AGV-B03", "P3");
            state("AGV-B02", sid, "J1", true, false);
        };
        waitSeconds(41, enRoute); // START + 100
        handler.onStep("V1", "S1", "END", "OK");
        assertNull(task(L2).agvId());

        int before = rec.calls.size();
        state("AGV-B02", sid, "D_S1", false, true); // 도착
        List<String> after = rec.calls.subList(before, rec.calls.size());
        int release = after.indexOf("release:AGV-B02");
        int leg2 = after.indexOf("request:AGV-B02:" + L2);
        assertTrue(release >= 0 && leg2 > release, "도착 → 예약을 놓고 → leg 2 허가: " + after);
        assertEquals("AGV-B02", task(L2).agvId());
    }

    // ---- 9. 충전이 필요한 AGV 는 고르지 않는다 ----
    @Test
    void anAgvThatNeedsChargingIsNotChosen() throws Exception {
        build(false, true);
        state("AGV-B02", "", "P2", 15.0, false, true, "", ""); // 충전 진입 기준(20%) 아래
        idle("AGV-B01", "P1");
        idle("AGV-B03", "P3");
        bus.publish(Topics.PLAN_RELEASED, FmsMqttHandlerTest.ONE_CAR_PLAN);
        handler.onBodyRegistered("PLAN-1", 1, "V1");
        handler.onStep("V1", "BF", "ARRIVE", null);
        assertEquals("AGV-B03", task(L1).agvId(), "B02 는 충전 대상이라 B03");
        deliverLeg1("AGV-B03", L1);
        Runnable keep = () -> {
            idle("AGV-B01", "P1");
            idle("AGV-B03", "P3");
            state("AGV-B02", "", "P2", 15.0, false, true, "", "");
        };
        keep.run();
        handler.onStep("V1", "S1", "START", null);
        waitSeconds(54, keep);
        assertEquals(List.of(), stageOrders(), "B03(35 m) 기준 100 − 35 − 10 = 55");
        waitSeconds(1, keep);
        List<JsonNode> st = stageOrders();
        assertEquals(1, st.size());
        assertEquals("AGV-B03", st.get(0).get("serialNumber").asString(), "B02(32 m)가 더 가깝지만 충전 대상");
    }
}
