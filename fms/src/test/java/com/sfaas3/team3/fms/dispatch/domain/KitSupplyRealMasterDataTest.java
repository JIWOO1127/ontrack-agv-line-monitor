package com.sfaas3.team3.fms.dispatch.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sfaas3.team3.fms.cell.domain.CellSelector;
import com.sfaas3.team3.fms.cell.domain.CellSelector.CellStatus;
import com.sfaas3.team3.fms.common.JsonSupport;
import com.sfaas3.team3.fms.dispatch.domain.Dispatcher.Assignment;
import com.sfaas3.team3.fms.fleet.domain.FleetRegistry;
import com.sfaas3.team3.fms.fleet.domain.FleetRegistry.AgvReport;
import com.sfaas3.team3.fms.masterdata.adapter.MasterDataLoader;
import com.sfaas3.team3.fms.masterdata.domain.MasterData;
import com.sfaas3.team3.fms.route.domain.RouteFinder;
import com.sfaas3.team3.fms.task.domain.Task;
import com.sfaas3.team3.fms.task.domain.TaskBoard;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * T3-45: 가짜 기준정보가 아니라 팀 기준정보(`docs/design/master-data`)로, 부품 AGV 가 키팅대(ST-KT)에서 각 셀 남쪽 도킹
 * (ST-S1-S ~ ST-S4-S)까지 실제로 갈 수 있고, 그 구간 길이가 `route_matrix.json`(R-P01~04)과 같은지 확인한다.
 */
class KitSupplyRealMasterDataTest {
    static final Path DIR = Path.of("..", "docs", "design", "master-data");
    static final Instant T = Instant.parse("2026-11-16T01:00:00Z");

    final MasterData md = MasterDataLoader.load(DIR);
    final Clock clock = Clock.fixed(T, ZoneOffset.UTC);

    private Dispatcher.Round dispatchFor(String zone, String agvId) {
        TaskBoard board = new TaskBoard(clock, md.settings().bufferStation(), md.settings().inspectionStation(),
                md::nodeOfStation);
        FleetRegistry fleet = new FleetRegistry(clock, md.settings().commLost(), md.agvs().keySet());
        String home = md.nodeOfStation(agvId.equals("AGV-P02") ? "ST-WAIT-P2" : "ST-WAIT-P1").orElseThrow(); // AGV마다 자기 대기 자리
        fleet.onReport(new AgvReport(agvId, null, home, false, 80.0, 0, false));
        board.requestKitSupply(zone, "KIT-" + zone, 3, T, "ST-KT", "ST-" + zone + "-S").orElseThrow();
        Dispatcher dispatcher = new Dispatcher(md, new RouteFinder(md.graph()), new CellSelector());
        return dispatcher.dispatch(board, fleet, id -> new CellStatus(id, false, false));
    }

    @Test
    void everyCellSouthDockIsReachableFromTheKittingStationByPartsAgv() {
        for (String zone : List.of("S1", "S2", "S3", "S4")) {
            Dispatcher.Round r = dispatchFor(zone, "AGV-P01");
            assertEquals(1, r.assignments().size(), zone + ": " + r.waiting());
            Assignment a = r.assignments().get(0);
            assertEquals("AGV-P01", a.agvId());
            assertTrue(a.nodePath().contains("D_KT"), zone + " 경로가 키팅대를 지난다: " + a.nodePath());
            assertEquals("D_" + zone + "S", a.nodePath().get(a.nodePath().size() - 1), zone + " 셀 남쪽 도킹에서 끝난다");
        }
    }

    @Test
    void bothPartsAgvsCanTakeTheTask() {
        assertEquals(1, dispatchFor("S2", "AGV-P01").assignments().size());
        assertEquals(1, dispatchFor("S2", "AGV-P02").assignments().size());
    }

    @Test
    void dropDistanceEqualsRouteMatrixKittingToCell() throws Exception {
        JsonNode rows = JsonSupport.readObject(
                Files.readString(DIR.resolve("route_matrix.json"), StandardCharsets.UTF_8)).get("rows");
        int checked = 0;
        for (JsonNode r : rows) {
            String to = r.get("to_station").asString();
            if (!r.get("from_station").asString().equals("ST-KT") || !to.matches("ST-S[1-4]-S")) {
                continue;
            }
            String zone = to.substring(3, 5);
            Assignment a = dispatchFor(zone, "AGV-P01").assignments().get(0);
            assertEquals(r.get("length_m").asDouble(), a.dropDistanceM(), 0.051, to + " 키팅대 → 도킹 길이");
            checked++;
        }
        assertEquals(4, checked, "R-P01~04");
    }

    @Test
    void policyZonesAllHaveASouthDockStation() {
        for (MasterData.KitPolicy p : md.kitPolicies()) {
            assertTrue(md.nodeOfStation("ST-" + p.zoneId() + "-S").isPresent(), p.zoneId() + " 남쪽 도킹 스테이션");
        }
        assertTrue(md.nodeOfStation("ST-KT").isPresent());
    }
}
