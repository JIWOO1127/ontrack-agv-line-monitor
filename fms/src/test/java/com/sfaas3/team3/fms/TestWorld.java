package com.sfaas3.team3.fms;

import com.sfaas3.team3.fms.cell.domain.CellSelector;
import com.sfaas3.team3.fms.cell.domain.CellSelector.CellStatus;
import com.sfaas3.team3.fms.dispatch.domain.Dispatcher;
import com.sfaas3.team3.fms.fleet.domain.FleetRegistry;
import com.sfaas3.team3.fms.fleet.domain.FleetRegistry.AgvReport;
import com.sfaas3.team3.fms.masterdata.domain.Graph;
import com.sfaas3.team3.fms.masterdata.domain.MasterData;
import com.sfaas3.team3.fms.masterdata.domain.MasterData.AgvProfile;
import com.sfaas3.team3.fms.masterdata.domain.MasterData.AgvType;
import com.sfaas3.team3.fms.masterdata.domain.MasterData.SpecRule;
import com.sfaas3.team3.fms.masterdata.domain.MasterData.Station;
import com.sfaas3.team3.fms.route.domain.RouteFinder;
import com.sfaas3.team3.fms.task.domain.Plan;
import com.sfaas3.team3.fms.task.domain.Plan.PlanItem;
import com.sfaas3.team3.fms.task.domain.TaskBoard;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * 테스트용 작은 공장. <b>실제 기준정보가 아니다</b>(master-data JSON 은 아직 받지 못했다).
 *
 * <pre>
 *   P1 -3- J1 -10- J2 -5- J3 -7- N_Q1
 *          |4       |6 |7 |8(J3-N_S4)... (아래 코드 참고)
 *        N_BF    N_S1 N_S2
 * </pre>
 */
public final class TestWorld {

    /** 가변 시계. */
    public static final class MutableClock extends Clock {
        private Instant now;

        public MutableClock(Instant start) {
            this.now = start;
        }

        public void advance(Duration d) {
            now = now.plus(d);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    public static final Instant T0 = Instant.parse("2026-11-16T01:00:00Z");

    public final MutableClock clock = new MutableClock(T0);
    public final MasterData md;
    public final RouteFinder routes;
    public final TaskBoard board;
    public final FleetRegistry fleet;
    public final Dispatcher dispatcher;
    public final Map<String, CellStatus> cellStatus = new HashMap<>();

    public TestWorld() {
        Graph g = Graph.builder()
                .addBidirectional("N_BF", "J1", 4, "BODY")
                .addBidirectional("P1", "J1", 3, "BODY")
                .addBidirectional("J1", "J2", 10, "BODY")
                .addBidirectional("P2", "J2", 2, "BODY")
                .addBidirectional("J2", "N_S1", 6, "BODY")
                .addBidirectional("J2", "N_S2", 7, "BODY")
                .addBidirectional("J2", "J3", 5, "BODY")
                .addBidirectional("P3", "J3", 1, "BODY")
                .addBidirectional("J3", "N_S4", 6, "BODY")
                .addBidirectional("J3", "N_Q1", 7, "BODY")
                .addBidirectional("PX", "PY", 2, "PARTS")     // 부품 통로망(차체 AGV 는 못 감)
                .addBidirectional("N_BF", "PX", 1, "PARTS")
                .addBidirectional("PY", "PZ", 2, "PARTS")       // 키트 공급: 키팅대(PX) → 셀 남쪽 도킹(PY, PZ)
                .addNode("ISLAND")                              // 이어진 길이 없는 노드
                .build();
        Map<String, Station> stations = Map.ofEntries(
                Map.entry("BF", new Station("BF", "N_BF")), Map.entry("S1", new Station("S1", "N_S1")),
                Map.entry("S2", new Station("S2", "N_S2")), Map.entry("S4", new Station("S4", "N_S4")),
                Map.entry("Q1", new Station("Q1", "N_Q1")),
                Map.entry("ST-KT", new Station("ST-KT", "PX")),
                Map.entry("ST-S2-S", new Station("ST-S2-S", "PY")),
                Map.entry("ST-S1-S", new Station("ST-S1-S", "PZ")));
        Map<String, AgvProfile> agvs = new java.util.LinkedHashMap<>();
        agvs.put("AGV-B01", new AgvProfile("AGV-B01", AgvType.BODY, "BODY"));
        agvs.put("AGV-B02", new AgvProfile("AGV-B02", AgvType.BODY, "BODY"));
        agvs.put("AGV-B03", new AgvProfile("AGV-B03", AgvType.BODY, "BODY"));
        agvs.put("AGV-P01", new AgvProfile("AGV-P01", AgvType.PARTS, "PARTS"));
        agvs.put("AGV-P02", new AgvProfile("AGV-P02", AgvType.PARTS, "PARTS")); // 보고하기 전에는 후보가 아니다
        Map<String, SpecRule> specs = Map.of(
                "CARGO", new SpecRule("CARGO", "S1", "S4"),
                "PASSENGER", new SpecRule("PASSENGER", "S2", "S4"),
                "CHASSIS", new SpecRule("CHASSIS", null, null)); // 실제 기준정보처럼 셀 없음(BF → Q1)
        md = new MasterData(g, stations, agvs, specs, MasterData.Settings.defaults());
        routes = new RouteFinder(g);
        board = new TaskBoard(clock, md.settings().bufferStation(), md.settings().inspectionStation(), md::nodeOfStation,
                spec -> { SpecRule r = md.specs().get(spec); return r == null || r.defaultCell() != null; });
        fleet = new FleetRegistry(clock, md.settings().commLost(), agvs.keySet());
        dispatcher = new Dispatcher(md, routes, new CellSelector());
    }

    public Function<String, CellStatus> cells() {
        return id -> cellStatus.getOrDefault(id, new CellStatus(id, false, false));
    }

    public static Plan plan(String planId, int version, PlanItem... items) {
        return new Plan(planId, version, List.of(items));
    }

    public static PlanItem item(int seq, String spec, int qty, int priority) {
        return new PlanItem(seq, spec, qty, null, priority);
    }

    /** AGV 가 해당 노드에서 쉬고 있다는 보고. */
    public void idleAt(String agvId, String node) {
        fleet.onReport(new AgvReport(agvId, null, node, false, 80.0, 0, false));
    }
}
