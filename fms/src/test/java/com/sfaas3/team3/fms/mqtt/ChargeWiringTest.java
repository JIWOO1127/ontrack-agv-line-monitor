package com.sfaas3.team3.fms.mqtt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
import com.sfaas3.team3.fms.masterdata.domain.MasterData.SpecRule;
import com.sfaas3.team3.fms.masterdata.domain.MasterData.Station;
import com.sfaas3.team3.fms.route.domain.RouteFinder;
import com.sfaas3.team3.fms.task.domain.TaskBoard;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** T3-44 2단계: 충전 도메인을 핸들러·배차에 연결한다(배터리 낮은 AGV 제외, 충전 order 발행, 완료 뒤 복귀). */
class ChargeWiringTest {
    static final JsonMapper JSON = JsonMapper.builder().build();
    static final String ORDER_FILTER = "uagv/v2/ontrack/+/order";

    MutableClock clock;
    InMemoryMessageBus bus;
    FmsMqttHandler handler;
    TaskBoard board;
    ChargeManager charge;

    @BeforeEach
    void setUp() {
        clock = new MutableClock(Instant.parse("2026-11-16T01:00:00Z"));
        Graph g = Graph.builder()
                .addBidirectional("N_BF", "J1", 4, "BODY").addBidirectional("P1", "J1", 3, "BODY")
                .addBidirectional("J1", "J2", 10, "BODY").addBidirectional("P2", "J2", 2, "BODY")
                .addBidirectional("J2", "N_S1", 6, "BODY").addBidirectional("J2", "N_Q1", 7, "BODY")
                .addBidirectional("J1", "D_CHB1", 5, "BODY").addBidirectional("J2", "D_CHB2", 4, "BODY")
                .build();
        Map<String, Station> stations = new LinkedHashMap<>();
        stations.put("BF", new Station("BF", "N_BF"));
        stations.put("S1", new Station("S1", "N_S1"));
        stations.put("Q1", new Station("Q1", "N_Q1"));
        stations.put("ST-CHB-1", new Station("ST-CHB-1", "D_CHB1"));
        stations.put("ST-CHB-2", new Station("ST-CHB-2", "D_CHB2"));
        Map<String, AgvProfile> agvs = new LinkedHashMap<>();
        for (String id : List.of("AGV-B01", "AGV-B02", "AGV-B03")) {
            agvs.put(id, new AgvProfile(id, AgvType.BODY, "BODY"));
        }
        MasterData md = new MasterData(g, stations, agvs, Map.of("CARGO", new SpecRule("CARGO", "S1", "S1")),
                MasterData.Settings.defaults());
        board = new TaskBoard(clock, "BF", "Q1", md::nodeOfStation, spec -> true);
        FleetRegistry fleet = new FleetRegistry(clock, Duration.ofSeconds(5), agvs.keySet());
        RouteFinder routes = new RouteFinder(g);
        Dispatcher dispatcher = new Dispatcher(md, routes, new CellSelector());
        ChargeSettings settings = new ChargeSettings(20, 80,
                List.of(new Charger("ST-CHB-1", "CH-B"), new Charger("ST-CHB-2", "CH-B")));
        charge = new ChargeManager(settings, Map.of("AGV-B01", "CH-B", "AGV-B02", "CH-B", "AGV-B03", "CH-B"));
        dispatcher.excludeWhen(charge::excludedFromAssignment);
        bus = new InMemoryMessageBus();
        handler = new FmsMqttHandler(bus, board, fleet, dispatcher, VdaOrderBuilder.defaults(clock),
                new FmsMessages(clock), id -> new CellStatus(id, false, false));
        handler.enableCharge(charge, new ChargeRouting(md, routes, fleet, settings));
        handler.start();
    }

    // ---- 도우미 ----
    void state(String agv, String node, double battery, boolean driving) {
        bus.publish(Topics.agvState(agv), "{\"orderId\":\"\",\"lastNodeId\":\"" + node + "\",\"driving\":" + driving
                + ",\"loads\":[],\"batteryState\":{\"batteryCharge\":" + battery + "},\"errors\":[],"
                + "\"nodeStates\":[],\"edgeStates\":[],\"actionStates\":[]}");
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

    List<String> nodesOf(JsonNode order) {
        List<String> nodes = new ArrayList<>();
        order.get("nodes").forEach(n -> nodes.add(n.get("nodeId").asString()));
        return nodes;
    }

    void oneCarArrivesAtBf() {
        bus.publish(Topics.PLAN_RELEASED, FmsMqttHandlerTest.ONE_CAR_PLAN);
        handler.onBodyRegistered("PLAN-1", 1, "V1");
        handler.onStep("V1", "BF", "ARRIVE", null);
    }

    // ---- 1. 배터리 낮은 AGV 를 건너뛰고 다음 가까운 AGV 가 맡는다 ----
    @Test
    void lowBatteryAgvGoesToChargeAndTheNextNearestAgvTakesTheTask() throws Exception {
        state("AGV-B01", "P1", 15.0, false); // BF 에 가장 가깝지만 배터리 낮음
        state("AGV-B02", "P2", 60.0, false);
        List<JsonNode> charge1 = ordersTo("AGV-B01");
        assertEquals(1, charge1.size(), "충전 order 가 나갔다");
        assertTrue(charge1.get(0).get("orderId").asString().startsWith("CHG-"));
        assertEquals(List.of("P1", "J1", "D_CHB1"), nodesOf(charge1.get(0)), "가장 가까운 빈 충전기까지");
        assertEquals(ChargeState.MOVING, charge.state("AGV-B01"));

        oneCarArrivesAtBf();
        assertEquals("AGV-B02", board.task("PLAN-1-1-1-L1").orElseThrow().agvId(), "B01 을 건너뛴다");
        assertEquals(1, ordersTo("AGV-B01").size(), "B01 에는 task order 가 없다");
    }

    @Test
    void chargeOrderIsInternalNoTaskOrAssignmentMessageGoesOut() {
        state("AGV-B01", "P1", 15.0, false);
        assertTrue(bus.publishedTo(Topics.FMS_TASK).isEmpty());
        assertTrue(bus.publishedTo(Topics.FMS_ASSIGNMENT).isEmpty());
    }

    // ---- 2. 충전기 두 기가 차면 세 번째는 기다린다 ----
    @Test
    void thirdLowBatteryAgvWaitsAndTakesTheFreedCharger() throws Exception {
        state("AGV-B01", "P1", 10.0, false);
        state("AGV-B02", "P2", 11.0, false);
        state("AGV-B03", "J1", 12.0, false);
        assertEquals(1, ordersTo("AGV-B01").size());
        assertEquals(1, ordersTo("AGV-B02").size());
        assertTrue(ordersTo("AGV-B03").isEmpty(), "충전기 두 기가 찼다");
        assertEquals(ChargeState.WAITING, charge.state("AGV-B03"));

        // B01 이 충전기에 도착해 충전하고 완료 기준에 닿는다
        state("AGV-B01", "D_CHB1", 10.0, false);
        assertEquals(ChargeState.CHARGING, charge.state("AGV-B01"));
        state("AGV-B01", "D_CHB1", 85.0, false);
        assertEquals(ChargeState.NONE, charge.state("AGV-B01"));
        List<JsonNode> third = ordersTo("AGV-B03");
        assertEquals(1, third.size(), "빈 충전기로 대기하던 AGV 가 간다");
        assertEquals("D_CHB1", nodesOf(third.get(0)).get(nodesOf(third.get(0)).size() - 1));
    }

    // ---- 3. 완료 기준 뒤 다시 배정 대상 ----
    @Test
    void agvIsAssignableAgainAfterChargingReachesTheReleaseLevel() throws Exception {
        state("AGV-B01", "P1", 15.0, false);
        state("AGV-B02", "P2", 15.0, false);
        state("AGV-B03", "J1", 15.0, false);
        oneCarArrivesAtBf();
        assertTrue(board.task("PLAN-1-1-1-L1").orElseThrow().agvId() == null, "모두 충전 대상이라 배정이 없다");

        state("AGV-B01", "D_CHB1", 15.0, false);
        state("AGV-B01", "D_CHB1", 82.0, false); // 충전 완료 → 대기 중이던 task 가 간다
        assertEquals("AGV-B01", board.task("PLAN-1-1-1-L1").orElseThrow().agvId());
    }

    // ---- 같은 이벤트 두 번 ----
    @Test
    void sameStateTwiceSendsOneChargeOrder() throws Exception {
        state("AGV-B01", "P1", 15.0, false);
        state("AGV-B01", "P1", 15.0, false);
        state("AGV-B01", "P1", 15.0, false);
        assertEquals(1, ordersTo("AGV-B01").size());
        assertEquals(1, charge.pool().occupied("CH-B"));
    }

    // ---- 통신이 끊기면 자리를 돌려준다 ----
    @Test
    void lostAgvGivesBackItsCharger() throws Exception {
        state("AGV-B01", "P1", 10.0, false);
        state("AGV-B02", "P2", 11.0, false);
        state("AGV-B03", "J1", 12.0, false);
        assertTrue(ordersTo("AGV-B03").isEmpty());
        handler.tick();
        for (int i = 0; i < 6; i++) { // B01 만 소식이 끊긴다
            clock.advance(Duration.ofSeconds(1));
            state("AGV-B02", "P2", 11.0, false);
            state("AGV-B03", "J1", 12.0, false);
            handler.tick();
        }
        assertEquals(1, ordersTo("AGV-B03").size(), "끊긴 AGV 의 충전기를 대기하던 AGV 가 받는다");
        assertFalse(charge.excludedFromAssignment("AGV-B01"), "끊긴 AGV 의 충전 상태는 풀린다");
    }

    @Test
    void healthyBatteryAgvIsNotSentToCharge() throws Exception {
        state("AGV-B01", "P1", 50.0, false);
        assertTrue(ordersTo("AGV-B01").isEmpty());
        assertFalse(charge.excludedFromAssignment("AGV-B01"));
    }

    // ---- 충전 order 실패·취소(T3-44 리뷰 규칙) ----
    /** orderId·오류 수·남은 경로를 고를 수 있는 state. */
    void stateOf(String agv, String orderId, String node, double battery, boolean driving, int errors,
            boolean routeEmpty) {
        StringBuilder errs = new StringBuilder();
        for (int i = 0; i < errors; i++) {
            errs.append(i == 0 ? "" : ",").append("{\"errorType\":\"orderError\"}");
        }
        bus.publish(Topics.agvState(agv), "{\"orderId\":\"" + orderId + "\",\"lastNodeId\":\"" + node
                + "\",\"driving\":" + driving + ",\"loads\":[],\"batteryState\":{\"batteryCharge\":" + battery
                + "},\"errors\":[" + errs + "],\"nodeStates\":" + (routeEmpty ? "[]" : "[{\"nodeId\":\"x\"}]")
                + ",\"edgeStates\":[],\"actionStates\":[]}");
    }

    String chargeOrderIdOf(String agv) throws Exception {
        return ordersTo(agv).get(0).get("orderId").asString();
    }

    @Test
    void rejectedChargeOrderFreesTheAgvAndItIsACandidateAgain() throws Exception {
        state("AGV-B01", "P1", 15.0, false);
        assertEquals(ChargeState.MOVING, charge.state("AGV-B01"));
        stateOf("AGV-B01", "", "P1", 50.0, false, 1, true); // order 를 거절했다(orderId 는 그대로, 오류가 생김)
        assertEquals(ChargeState.NONE, charge.state("AGV-B01"));
        assertEquals(0, charge.pool().occupied("CH-B"), "자리를 돌려준다");
        assertEquals(1, ordersTo("AGV-B01").size(), "같은 보고에서 order 를 다시 내지 않는다");

        stateOf("AGV-B01", "", "P1", 50.0, false, 0, true); // 오류가 풀렸다
        oneCarArrivesAtBf();
        assertEquals("AGV-B01", board.task("PLAN-1-1-1-L1").orElseThrow().agvId(), "다시 배정 후보");
    }

    @Test
    void stillLowBatteryIsJudgedAgainOnTheNextReport() throws Exception {
        state("AGV-B01", "P1", 15.0, false);
        stateOf("AGV-B01", "", "P1", 15.0, false, 1, true); // 실패
        assertEquals(ChargeState.NONE, charge.state("AGV-B01"));
        assertEquals(1, ordersTo("AGV-B01").size());
        stateOf("AGV-B01", "", "P1", 15.0, false, 1, true); // 오류가 남아 있는 동안은 충전 order 를 내지 않는다
        assertEquals(1, ordersTo("AGV-B01").size());
        assertEquals(ChargeState.NEEDED, charge.state("AGV-B01"));
        stateOf("AGV-B01", "", "P1", 15.0, false, 0, true); // 오류가 풀리면 다시 보낸다
        assertEquals(2, ordersTo("AGV-B01").size());
        assertEquals(ChargeState.MOVING, charge.state("AGV-B01"));
    }

    @Test
    void sameFailureReportTwiceIsHandledOnceAndOtherAgvsKeepTheirChargers() throws Exception {
        state("AGV-B01", "P1", 10.0, false);
        state("AGV-B02", "P2", 11.0, false);
        assertEquals(2, charge.pool().occupied("CH-B"));
        stateOf("AGV-B01", "", "P1", 10.0, false, 1, true);
        stateOf("AGV-B01", "", "P1", 10.0, false, 1, true);
        assertEquals(1, charge.pool().occupied("CH-B"), "B02 의 자리는 그대로, B01 의 자리만 한 번 돌려준다");
        assertEquals(ChargeState.MOVING, charge.state("AGV-B02"));
        assertEquals(1, ordersTo("AGV-B01").size());
        assertEquals(1, ordersTo("AGV-B02").size());
    }

    @Test
    void orderThatEndsWithoutReachingTheChargerIsAFailure() throws Exception {
        state("AGV-B01", "P1", 15.0, false);
        String id = chargeOrderIdOf("AGV-B01");
        stateOf("AGV-B01", id, "J1", 14.0, true, 0, false); // 받아서 달리는 중: 정상
        assertEquals(ChargeState.MOVING, charge.state("AGV-B01"));
        stateOf("AGV-B01", id, "J1", 14.0, false, 0, true); // 충전소가 아닌 곳에서 order 가 끝났다(취소 등)
        assertEquals(ChargeState.NONE, charge.state("AGV-B01"));
        assertEquals(0, charge.pool().occupied("CH-B"));
        assertEquals(1, ordersTo("AGV-B01").size(), "같은 보고에서 다시 내지 않는다");
    }

    @Test
    void arrivingAtTheChargerIsNotAFailureAndBeforeAcceptanceIsNotEither() throws Exception {
        state("AGV-B01", "P1", 15.0, false);
        String id = chargeOrderIdOf("AGV-B01");
        state("AGV-B01", "P1", 15.0, false); // 아직 order 를 받기 전(orderId 가 이전 것, 오류 없음)
        assertEquals(ChargeState.MOVING, charge.state("AGV-B01"));
        stateOf("AGV-B01", id, "D_CHB1", 15.0, false, 0, true); // 도착
        assertEquals(ChargeState.CHARGING, charge.state("AGV-B01"));
        assertEquals(1, charge.pool().occupied("CH-B"));
    }

    // ---- 실패·취소 뒤에도 AGV 가 실제로는 충전기 노드에 서 있는 경우(cancelOrder 는 AGV 를 옮기지 않는다) ----
    @Test
    void failedAgvStillStandingOnItsChargerGetsTheSameSlotAgainWhenItIsFree() throws Exception {
        state("AGV-B01", "D_CHB1", 15.0, false); // 이미 충전기 노드에 서 있다 → 한 노드짜리 order
        List<JsonNode> first = ordersTo("AGV-B01");
        assertEquals(List.of("D_CHB1"), nodesOf(first.get(0)));
        stateOf("AGV-B01", "", "D_CHB1", 15.0, false, 1, true); // order 거절. AGV 는 그 자리에 그대로 있다
        assertEquals(ChargeState.NONE, charge.state("AGV-B01"));
        assertEquals(1, charge.pool().occupied("CH-B"), "서 있는 자리는 유지한다");
        stateOf("AGV-B01", "", "D_CHB1", 15.0, false, 0, true); // 오류가 풀린 다음 보고: 배터리로 다시 판정
        assertEquals(2, ordersTo("AGV-B01").size());
        assertEquals(List.of("D_CHB1"), nodesOf(ordersTo("AGV-B01").get(1)), "서 있는 노드가 가장 가까워 같은 자리를 잡는다");
        assertEquals("ST-CHB-1", charge.pool().chargerOf("AGV-B01").orElseThrow().stationId());
    }

    /**
     * 정책(선택지 1): 충전 order 가 실패해도 AGV 가 실제로는 그 충전기 노드에 서 있으면 자리를 점유로 유지한다.
     * 시뮬레이터는 점유 상호 배제를 하지 않고 cancelOrder 도 AGV 를 옮기지 않아서, 비운 것으로 보면 대기 AGV 가 같은
     * 노드로 가 겹친다. (이전에는 이 시험이 "대기 AGV 가 그 노드로 간다"는 위험한 현재 동작을 고정하고 있었다.)
     */
    @Test
    void slotUnderAStandingFailedAgvIsKeptSoAWaitingAgvIsNotSentThere() throws Exception {
        state("AGV-B01", "D_CHB1", 10.0, false);
        state("AGV-B02", "P2", 11.0, false);
        state("AGV-B03", "J1", 12.0, false);
        assertTrue(ordersTo("AGV-B03").isEmpty(), "충전기가 모두 찼다");
        stateOf("AGV-B01", "", "D_CHB1", 10.0, false, 1, true); // B01 실패, 물리적으로는 D_CHB1 에 서 있다
        assertTrue(ordersTo("AGV-B03").isEmpty(), "B01 이 서 있는 노드로 B03 를 보내지 않는다");
        assertEquals(2, charge.pool().occupied("CH-B"), "B01 의 자리는 유지된다");
        assertEquals(ChargeState.WAITING, charge.state("AGV-B03"));
        assertEquals(1, ordersTo("AGV-B01").size(), "같은 보고에서 B01 order 를 다시 내지 않는다");

        stateOf("AGV-B01", "", "J1", 50.0, true, 0, true); // 충전기 노드를 떠났다
        List<JsonNode> toB03 = ordersTo("AGV-B03");
        assertEquals(1, toB03.size(), "떠난 뒤에는 자리를 돌려주고 대기 AGV 가 받는다");
        assertEquals("D_CHB1", nodesOf(toB03.get(0)).get(nodesOf(toB03.get(0)).size() - 1));
    }

    @Test
    void sameFailureReportTwiceWhileStandingKeepsOneSlotAndOneOrder() throws Exception {
        state("AGV-B01", "D_CHB1", 10.0, false);
        stateOf("AGV-B01", "", "D_CHB1", 10.0, false, 1, true);
        stateOf("AGV-B01", "", "D_CHB1", 10.0, false, 1, true);
        assertEquals(1, charge.pool().occupied("CH-B"));
        assertEquals(1, ordersTo("AGV-B01").size());
        stateOf("AGV-B01", "", "D_CHB1", 10.0, false, 0, true); // 오류가 풀리면 같은 자리로 다시 판정
        assertEquals(2, ordersTo("AGV-B01").size());
        assertEquals(1, charge.pool().occupied("CH-B"));
        assertEquals("ST-CHB-1", charge.pool().chargerOf("AGV-B01").orElseThrow().stationId());
    }

    @Test
    void chargingIsOffWhenNotEnabled() throws Exception {
        setUpWithoutCharge();
        state("AGV-B01", "P1", 5.0, false);
        assertTrue(ordersTo("AGV-B01").isEmpty());
    }

    private void setUpWithoutCharge() {
        // enableCharge 를 부르지 않은 핸들러는 기존과 똑같이 동작한다
        bus = new InMemoryMessageBus();
        MutableClock c2 = new MutableClock(Instant.parse("2026-11-16T01:00:00Z"));
        Graph g = Graph.builder().addBidirectional("P1", "J1", 3, "BODY").build();
        MasterData md = new MasterData(g, Map.of(), Map.of("AGV-B01", new AgvProfile("AGV-B01", AgvType.BODY, "BODY")),
                Map.of(), MasterData.Settings.defaults());
        TaskBoard b2 = new TaskBoard(c2, "BF", "Q1", md::nodeOfStation, spec -> true);
        FleetRegistry f2 = new FleetRegistry(c2, Duration.ofSeconds(5), md.agvs().keySet());
        FmsMqttHandler h2 = new FmsMqttHandler(bus, b2, f2, new Dispatcher(md, new RouteFinder(g), new CellSelector()),
                VdaOrderBuilder.defaults(c2), new FmsMessages(c2), id -> new CellStatus(id, false, false));
        h2.start();
    }
}
