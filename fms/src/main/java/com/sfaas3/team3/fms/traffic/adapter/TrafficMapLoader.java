package com.sfaas3.team3.fms.traffic.adapter;

import com.sfaas3.team3.fms.common.JsonSupport;
import com.sfaas3.team3.fms.traffic.domain.TrafficMap;
import com.sfaas3.team3.fms.traffic.domain.TrafficMap.LinkSpec;
import com.sfaas3.team3.fms.traffic.domain.TrafficMap.NodeSpec;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.databind.JsonNode;

/**
 * 기준정보 `nodes.json`·`edges.json`을 읽어 {@link TrafficMap}으로 만든다(T3-42 2-2).
 * {@code MasterDataLoader} 와 같은 파일을 보지만 그 클래스는 건드리지 않고 이 어댑터가 따로 읽는다
 * (masterdata 는 traffic 을 몰라야 하는 아래 계층이라서).
 *
 * <p>읽는 열: 노드 `node_id`·`kind`, 간선 `from_node`·`to_node`·`network`·`direction`·`traffic_zone`(없거나 빈 값이면 구역 아님).
 * 간선 방향은 "양방향"과 "단방향"(from_node → to_node)만 받는다(기준정보 로더와 같다, T3-109). 여러 대가 함께 있을 수 있는 노드 종류는
 * {@link TrafficMap#DEFAULT_MULTI_OCCUPANCY_KINDS}(park)이며 이것은 <b>가정</b>이다(바꾸려면 {@link #load(Path, java.util.Collection)}).
 */
public final class TrafficMapLoader {
    private TrafficMapLoader() {}

    public static TrafficMap load(Path dir) {
        return load(dir, TrafficMap.DEFAULT_MULTI_OCCUPANCY_KINDS);
    }

    public static TrafficMap load(Path dir, java.util.Collection<String> multiOccupancyKinds) {
        List<NodeSpec> nodes = new ArrayList<>();
        for (JsonNode n : rows(dir, "nodes")) {
            nodes.add(new NodeSpec(JsonSupport.text(n, "node_id"), JsonSupport.textOrNull(n, "kind")));
        }
        List<LinkSpec> links = new ArrayList<>();
        for (JsonNode e : rows(dir, "edges")) {
            String direction = JsonSupport.text(e, "direction");
            boolean bidirectional = switch (direction) {
                case "양방향" -> true;
                case "단방향" -> false; // T3-109: from_node → to_node 쪽으로만
                default -> throw new IllegalArgumentException("알 수 없는 간선 방향: " + direction);
            };
            links.add(new LinkSpec(JsonSupport.text(e, "from_node"), JsonSupport.text(e, "to_node"),
                    JsonSupport.textOrNull(e, "network"), JsonSupport.textOrNull(e, "traffic_zone"), bidirectional));
        }
        return TrafficMap.of(nodes, links, multiOccupancyKinds);
    }

    /** AGV 별 대기 장소 노드: agvs.json 의 home_station → stations.json 의 node_id. 찾지 못하는 AGV 는 넣지 않는다. */
    public static java.util.Map<String, String> homeNodes(Path dir) {
        java.util.Map<String, String> nodeOfStation = new java.util.HashMap<>();
        for (JsonNode s : rows(dir, "stations")) {
            String node = JsonSupport.textOrNull(s, "node_id");
            if (node != null) {
                nodeOfStation.put(JsonSupport.text(s, "station_id"), node);
            }
        }
        java.util.Map<String, String> homes = new java.util.LinkedHashMap<>();
        for (JsonNode a : rows(dir, "agvs")) {
            String station = JsonSupport.textOrNull(a, "home_station");
            if (station != null && nodeOfStation.containsKey(station)) {
                homes.put(JsonSupport.text(a, "agv_id"), nodeOfStation.get(station));
            }
        }
        return homes;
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
