package com.sfaas3.team3.fms.masterdata.adapter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sfaas3.team3.fms.common.JsonSupport;
import com.sfaas3.team3.fms.masterdata.domain.MasterData;
import com.sfaas3.team3.fms.route.domain.Route;
import com.sfaas3.team3.fms.route.domain.RouteFinder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** 단계 1 완료 기준(T3-10 §4): 내 최단 경로 = `route_matrix.json` 222쌍(11/20 대기 자리 분리 뒤)의 node_path, length_m. */
class RouteMatrixTest {
    static final Path DIR = Path.of("..", "docs", "design", "master-data");

    @Test
    void loaderReadsTeamMasterData() {
        MasterData md = MasterDataLoader.load(DIR);
        assertEquals(List.of("AGV-B01", "AGV-B02", "AGV-B03", "AGV-B04", "AGV-P01", "AGV-P02"),
                List.copyOf(md.agvs().keySet()));
        assertEquals("D_S2", md.nodeOfStation("S2").orElseThrow(), "구역 ID 로도 찾는다");
        assertEquals("D_S2", md.nodeOfStation("ST-S2-N").orElseThrow());
        assertEquals("ST-S2-N", md.stations().get("S2").stationId());
        assertEquals("S2", md.specs().get("CARGO").defaultCell());
        assertEquals("S4", md.specs().get("CARGO").overflowCell());
        assertEquals(null, md.specs().get("CHASSIS").defaultCell(), "CHASSIS 는 셀이 없다('없음')");
        assertEquals(5, md.settings().commLost().toSeconds());
        assertEquals(1.2, md.settings().emptySpeedMps(), 1e-9);
        assertEquals(1.0, md.settings().loadedSpeedMps(), 1e-9);
    }

    @Test
    void myShortestRoutesEqualRouteMatrix() throws Exception {
        MasterData md = MasterDataLoader.load(DIR);
        RouteFinder finder = new RouteFinder(md.graph());
        JsonNode rows = JsonSupport.readObject(
                Files.readString(DIR.resolve("route_matrix.json"), StandardCharsets.UTF_8)).get("rows");
        assertEquals(222, rows.size());
        List<String> mismatches = new ArrayList<>();
        for (JsonNode r : rows) {
            String from = r.get("from_station").asString();
            String to = r.get("to_station").asString();
            List<String> expected = List.of(r.get("node_path").asString().split("\s*→\s*"));
            Route mine = finder.find(md.nodeOfStation(from).orElseThrow(), md.nodeOfStation(to).orElseThrow(),
                    r.get("network").asString());
            double len = r.get("length_m").asDouble();
            if (!mine.nodePath().equals(expected) || Math.abs(mine.lengthM() - len) > 0.051) {
                mismatches.add(from + "→" + to + " 내 경로 " + mine.nodePath() + " " + mine.lengthM()
                        + " / 기준 " + expected + " " + len);
            }
        }
        assertTrue(mismatches.isEmpty(), mismatches.size() + "쌍 불일치:\n" + String.join("\n", mismatches));
    }
}
