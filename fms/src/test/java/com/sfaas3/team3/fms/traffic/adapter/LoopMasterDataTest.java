package com.sfaas3.team3.fms.traffic.adapter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sfaas3.team3.fms.common.JsonSupport;
import com.sfaas3.team3.fms.masterdata.adapter.MasterDataLoader;
import com.sfaas3.team3.fms.masterdata.domain.Edge;
import com.sfaas3.team3.fms.masterdata.domain.MasterData;
import com.sfaas3.team3.fms.route.domain.Route;
import com.sfaas3.team3.fms.route.domain.RouteFinder;
import com.sfaas3.team3.fms.traffic.domain.TrafficMap;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * 단방향 순환로 지도(T3-109, ADR-0023, docs/design/master-data-loop)를 FMS 가 읽는다.
 * 지도는 생성기(tools/master-data/gen_loop_layout.py)가 만든다. 노드 ID 는 그 폴더 기준이다.
 */
class LoopMasterDataTest {
    static final Path LOOP = Path.of("..", "docs", "design", "master-data-loop");

    @Test
    void masterDataLoaderReadsOneWayEdgesInTheirDirectionOnly() {
        MasterData md = MasterDataLoader.load(LOOP);
        assertEquals(6, md.agvs().size());
        assertTrue(md.graph().edgesFrom("V_S1").stream().map(Edge::to).anyMatch("VS0158"::equals));
        assertFalse(md.graph().edgesFrom("VS0158").stream().map(Edge::to).anyMatch("V_S1"::equals),
                "단방향 간선은 거꾸로 넣지 않는다");
        assertTrue(md.graph().edgesFrom("D_S1").stream().map(Edge::to).anyMatch("V_S1"::equals), "도크 곁가지는 양방향");
        assertTrue(md.graph().edgesFrom("V_S1").stream().map(Edge::to).anyMatch("D_S1"::equals));
    }

    @Test
    void routeFinderMatchesEveryRowOfTheLoopRouteMatrix() throws Exception {
        MasterData md = MasterDataLoader.load(LOOP);
        RouteFinder finder = new RouteFinder(md.graph());
        JsonNode rows = JsonSupport.readObject(
                Files.readString(LOOP.resolve("route_matrix.json"), StandardCharsets.UTF_8)).get("rows");
        assertTrue(rows.size() > 100, "행 수: " + rows.size());
        List<String> mismatches = new ArrayList<>();
        for (JsonNode r : rows) {
            String from = r.get("from_station").asString();
            String to = r.get("to_station").asString();
            List<String> expected = List.of(r.get("node_path").asString().split("\\s*→\\s*"));
            Route mine = finder.find(md.nodeOfStation(from).orElseThrow(), md.nodeOfStation(to).orElseThrow(),
                    r.get("network").asString());
            if (!mine.nodePath().equals(expected)) {
                mismatches.add(from + "→" + to + " 내 경로 " + mine.nodePath() + " / 기준 " + expected);
            }
        }
        assertTrue(mismatches.isEmpty(), mismatches.size() + "쌍 불일치:\n" + String.join("\n", mismatches));
    }

    @Test
    void trafficMapLoaderReadsTheLoopAndFindsTheNoStopNodes() {
        TrafficMap m = TrafficMapLoader.load(LOOP);
        assertTrue(m.hasLink("V_S1", "VS0158"));
        assertFalse(m.hasLink("VS0158", "V_S1"));
        assertEquals(Set.of("INT-01"), m.zoneIds());
        assertEquals(Set.of("INT-01"), m.zonesOfNode("PS_KT"), "키팅대 입구는 단방향 둘 + 곁가지 하나가 걸린 교차로");
        assertEquals(Set.of("INT-01"), m.zonesOfNode("D_KT"));
        for (String n : List.of("V_S1", "V_S2", "V_S3", "V_S4", "PS_KT")) {
            assertTrue(m.isNoStop(n), "도크 입구는 정지 금지: " + n);
        }
        for (String n : List.of("D_S1", "D_BF", "D_Q1", "D_KT", "D_WB", "VS0158")) {
            assertFalse(m.isNoStop(n), "도크·평범한 차선 노드는 설 수 있다: " + n);
        }
    }
}
