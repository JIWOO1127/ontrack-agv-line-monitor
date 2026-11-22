package com.sfaas3.team3.fms.masterdata.adapter;

import com.sfaas3.team3.fms.charge.domain.ChargeSettings;
import com.sfaas3.team3.fms.common.JsonSupport;
import com.sfaas3.team3.fms.masterdata.domain.Graph;
import com.sfaas3.team3.fms.masterdata.domain.MasterData;
import com.sfaas3.team3.fms.masterdata.domain.MasterData.AgvProfile;
import com.sfaas3.team3.fms.masterdata.domain.MasterData.AgvType;
import com.sfaas3.team3.fms.masterdata.domain.MasterData.KitPolicy;
import com.sfaas3.team3.fms.masterdata.domain.MasterData.Settings;
import com.sfaas3.team3.fms.masterdata.domain.MasterData.SpecRule;
import com.sfaas3.team3.fms.masterdata.domain.MasterData.Station;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;

/**
 * `docs/design/master-data/*.json` (nodes, edges, stations, agvs, specs, settings)을 읽어 {@link MasterData} 로 만든다.
 * 없거나 틀리면 예외 — 기준정보가 없으면 시작하지 않는다(명세서 C04).
 *
 * <p>스테이션은 두 가지 키로 넣는다: 기준정보 ID(`ST-S2-N`)와, 차체 스테이션에 한해 구역 ID(`S2`, `BF`, `Q1`).
 * 계획·차량 이벤트의 `step_id` 가 구역 ID 라서 도메인은 구역 ID 로 부르고, 내보내는 메시지는 {@link Station#stationId()}
 * 로 기준정보 ID 를 쓴다. 간선에는 ID 열이 없어 `edgeId` 는 "{from}->{to}" 로 만든다(기준정보에 ID 열이 생기면 교체).
 */
public final class MasterDataLoader {
    private MasterDataLoader() {}

    public static MasterData load(Path dir) {
        JsonNode nodes = rows(dir, "nodes");
        JsonNode edges = rows(dir, "edges");
        JsonNode stations = rows(dir, "stations");
        JsonNode agvs = rows(dir, "agvs");
        JsonNode specs = rows(dir, "specs");
        JsonNode settings = rows(dir, "settings");

        Graph.Builder g = Graph.builder();
        for (JsonNode n : nodes) {
            g.addNode(JsonSupport.text(n, "node_id"));
        }
        for (JsonNode e : edges) {
            String direction = JsonSupport.text(e, "direction");
            double len = JsonSupport.number(e, "length_m");
            String from = JsonSupport.text(e, "from_node");
            String to = JsonSupport.text(e, "to_node");
            String network = JsonSupport.text(e, "network");
            if (direction.equals("양방향")) {
                g.addBidirectional(from, to, len, network);
            } else if (direction.equals("단방향")) {
                g.addEdge(from, to, len, network); // T3-109: from → to 한 방향만
            } else {
                throw new IllegalArgumentException("알 수 없는 간선 방향: " + direction);
            }
        }
        Graph graph = g.build();

        Map<String, Station> st = new LinkedHashMap<>();
        for (JsonNode s : stations) {
            String id = JsonSupport.text(s, "station_id");
            String node = JsonSupport.text(s, "node_id");
            if (!graph.hasNode(node)) {
                throw new IllegalArgumentException("스테이션 " + id + " 의 노드가 그래프에 없다: " + node);
            }
            Station station = new Station(id, node);
            st.put(id, station);
            if ("차체".equals(JsonSupport.text(s, "agv_kind"))) {
                st.putIfAbsent(JsonSupport.text(s, "zone_id"), station);
            }
        }

        Map<String, AgvProfile> ag = new LinkedHashMap<>();
        for (JsonNode a : agvs) {
            String kind = JsonSupport.text(a, "agv_kind");
            AgvType type = switch (kind) {
                case "차체" -> AgvType.BODY;
                case "부품" -> AgvType.PARTS;
                default -> throw new IllegalArgumentException("알 수 없는 agv_kind: " + kind);
            };
            String id = JsonSupport.text(a, "agv_id");
            ag.put(id, new AgvProfile(id, type, kind));
        }

        Map<String, SpecRule> sp = new LinkedHashMap<>();
        for (JsonNode s : specs) {
            String code = JsonSupport.text(s, "spec_code");
            sp.put(code, new SpecRule(code, cell(s, "default_cell"), cell(s, "overflow_cell")));
        }

        Settings d = Settings.defaults();
        Duration commLost = d.commLost();
        double empty = d.emptySpeedMps();
        double loaded = d.loadedSpeedMps();
        Duration reassignWait = d.reassignWait();
        Duration stallAfter = d.agvStallAfter();
        boolean parkOn = d.parkReturnEnabled();
        Duration parkAfter = d.parkReturnAfter();
        Double chargeEntry = null;
        Double chargeRelease = null;
        for (JsonNode s : settings) {
            switch (JsonSupport.text(s, "item")) {
                case "통신 끊김 판정 시간" -> commLost = Duration.ofSeconds(JsonSupport.integer(s, "value"));
                case "AGV 무적재 속도" -> empty = JsonSupport.number(s, "value");
                case "AGV 적재 속도" -> loaded = JsonSupport.number(s, "value");
                case "충전 진입 기준" -> chargeEntry = JsonSupport.number(s, "value");
                case "충전 완료 기준" -> chargeRelease = JsonSupport.number(s, "value");
                case "재배정 대기 시간" -> reassignWait = Duration.ofSeconds(JsonSupport.integer(s, "value"));
                case "AGV 진행 없음 판정 시간" -> stallAfter = Duration.ofSeconds(JsonSupport.integer(s, "value")); // T3-75 와 같은 행
                case "대기 자리 복귀" -> parkOn = "켜짐".equals(JsonSupport.textOrNull(s, "value")); // T3-92: 켜짐만 켬
                case "대기 자리 복귀 대기 시간" -> parkAfter = Duration.ofSeconds(JsonSupport.integer(s, "value"));
                default -> { }
            }
        }
        List<KitPolicy> kits = new ArrayList<>();
        for (JsonNode k : rows(dir, "inventory_policy")) {
            kits.add(new KitPolicy(JsonSupport.text(k, "zone_id"), JsonSupport.text(k, "kit_code"),
                    JsonSupport.integer(k, "init_stock"), JsonSupport.integer(k, "max_stock"),
                    JsonSupport.integer(k, "reorder_point"), JsonSupport.integer(k, "supply_qty")));
        }
        // 충전 관리는 진입·완료 기준이 둘 다 있을 때만 켠다. 값이 서로 맞지 않으면 ChargeSettings 가 예외를 낸다.
        ChargeSettings charge = null;
        Map<String, String> chargeZones = new LinkedHashMap<>();
        for (JsonNode a : agvs) {
            JsonNode z = a.get("charge_zone");
            if (z != null && z.isString() && !z.asString().isBlank()) {
                chargeZones.put(JsonSupport.text(a, "agv_id"), z.asString());
            }
        }
        // T3-92: AGV → 대기 자리 노드. 모르는 스테이션이면 넣지 않는다(그 AGV 는 복귀하지 않음)
        Map<String, String> homes = new LinkedHashMap<>();
        for (JsonNode a : agvs) {
            Station home = st.get(JsonSupport.textOrNull(a, "home_station"));
            if (home != null) {
                homes.put(JsonSupport.text(a, "agv_id"), home.nodeId());
            }
        }
        if (chargeEntry != null && chargeRelease != null) {
            List<ChargeSettings.Charger> chargers = new ArrayList<>();
            for (JsonNode s : stations) {
                if ("충전".equals(JsonSupport.text(s, "station_type"))) {
                    chargers.add(new ChargeSettings.Charger(JsonSupport.text(s, "station_id"),
                            JsonSupport.text(s, "zone_id")));
                }
            }
            charge = new ChargeSettings(chargeEntry, chargeRelease, chargers);
        }
        return new MasterData(graph, st, ag, sp,
                new Settings(commLost, d.bufferStation(), d.inspectionStation(), empty, loaded, reassignWait, stallAfter,
                        parkOn, parkAfter),
                List.copyOf(kits), charge, Map.copyOf(chargeZones), Map.copyOf(homes));
    }

    /**
     * T3-ZZZ: 셀 → 사이클(구역 시트 zones.json 의 cycle_sec). zone_type 이 "셀"이고 값이 양수인 숫자만 넣는다.
     * S4 처럼 문자열("사양별 셀과 같음")이면 넣지 않는다(선행 대기 정책이 사양의 기본 셀 사이클을 쓴다).
     * 파일이 없거나 읽을 수 없으면 빈 맵: 선행 대기만 못 할 뿐 FMS 시작은 막지 않는다(선행 대기는 선택 기능).
     */
    public static Map<String, Duration> cellCycles(Path dir) {
        JsonNode zones;
        try {
            zones = rows(dir, "zones");
        } catch (RuntimeException e) { // 없음·빈 시트·JSON 형식 오류
            return Map.of();
        }
        Map<String, Duration> out = new LinkedHashMap<>();
        for (JsonNode z : zones) {
            JsonNode cycle = z.get("cycle_sec");
            if ("셀".equals(JsonSupport.textOrNull(z, "zone_type")) && cycle != null && cycle.isNumber()
                    && cycle.asDouble() > 0) {
                out.put(JsonSupport.text(z, "zone_id"), Duration.ofSeconds(Math.round(cycle.asDouble())));
            }
        }
        return Map.copyOf(out);
    }

    /** "없음" 은 셀이 없다는 뜻(CHASSIS). */
    private static String cell(JsonNode row, String field) {
        String v = JsonSupport.textOrNull(row, field);
        return v == null || v.equals("없음") ? null : v;
    }

    private static JsonNode rows(Path dir, String sheet) {
        Path file = dir.resolve(sheet + ".json");
        try {
            JsonNode root = JsonSupport.readObject(Files.readString(file, StandardCharsets.UTF_8));
            JsonNode rows = root.get("rows");
            if (rows == null || !rows.isArray() || rows.isEmpty()) {
                throw new IllegalArgumentException(file + ": rows 가 비어 있다");
            }
            return rows;
        } catch (IOException e) {
            throw new IllegalArgumentException("기준정보를 읽을 수 없다: " + file, e);
        }
    }
}
