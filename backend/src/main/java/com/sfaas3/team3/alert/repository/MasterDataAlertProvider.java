package com.sfaas3.team3.alert.repository;

import com.sfaas3.team3.alert.domain.AlertMasterData;
import com.sfaas3.team3.alert.domain.AlertSettings;
import com.sfaas3.team3.masterdata.domain.EmptyMasterDataDefaults;
import com.sfaas3.team3.masterdata.service.MasterDataQueryService;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * M9 기준값(AlertSettings)과 계산용 기준정보(AlertMasterData)를 M7 공용 조회 서비스(MasterDataQueryService)로 읽는다.
 * 숫자는 모두 시트에서 온다. 시트에 없는 두 값(해제 유지 시간, 인버터 설비)만 설정에서 받는다 (decision D-057, D-059).
 */
public class MasterDataAlertProvider {

    private static final String CHARGER = "충전기";

    private static final Logger log = LoggerFactory.getLogger(MasterDataAlertProvider.class);

    // 운영 기준 시트(settings)의 item 이름
    static final String TAKT = "정격 택트";
    static final String BF_CAPACITY = "BF 버퍼 칸 수";
    static final String WARN = "정지 권고 주의 기준";
    static final String CRITICAL = "정지 권고 기준";
    static final String CLEAR = "정지 권고 해제 기준";
    static final String PERIOD = "정지 권고 판정 주기";
    static final String CHARGE_ENTRY = "충전 진입 기준";
    static final String INSPECTION_STOP = "검사 라인 대기 정지 기준";
    static final String INSPECTION_RESTART = "검사 라인 재가동 여유";
    static final String COMM_LOST = "통신 끊김 판정 시간"; // M8과 같은 값 (D-032)
    static final String AGV_STALL = "AGV 진행 없음 판정 시간"; // FMS T3-77과 같은 행

    // 시트에 행이 없을 때만 쓰는 기본값. 근거: 11/18 T3-24 F 정상 정차 최대 6.3초, 멈춤 588초+ (계산값, docs/plan/T3-75.md)
    static final Duration DEFAULT_AGV_STALL = Duration.ofSeconds(20);

    // 구역·AGV·스테이션 시트의 구분 값
    static final String CONVEYOR = "컨베이어";
    static final String BUFFER = "버퍼";
    static final String CELL = "셀";
    static final String BODY = "차체";
    static final String ONE_WAY = "단방향"; // 간선 시트 direction (T3-109). 그 밖("양방향")은 두 방향 모두
    static final String KIT_DROPOFF = "키트 하역"; // 스테이션 시트 station_type (T3-93)
    static final String TIME_EMPTY_PREFIX = "time_empty_s"; // 거리표 열 이름 "time_empty_s (1.2 m/s)"
    /** 거리표 시간 열 이름에 적힌 계산 속도. "time_empty_s (1.2 m/s)" → 1.2 (T3-98) */
    static final java.util.regex.Pattern SPEED_IN_COLUMN = java.util.regex.Pattern.compile("\\(([0-9]+(?:\\.[0-9]+)?) m/s\\)");
    static final String EMPTY_SPEED = "AGV 무적재 속도";

    private final MasterDataQueryService query;
    private final Duration clearHold;
    private final Set<String> inverterEquipIds;

    public MasterDataAlertProvider(MasterDataQueryService query, Duration clearHold, Set<String> inverterEquipIds) {
        this.query = query;
        this.clearHold = clearHold;
        this.inverterEquipIds = Set.copyOf(inverterEquipIds);
    }

    /**
     * 지금 버전 하나에 고정한 읽기. settings()와 master()를 같은 버전에서 읽을 때 쓴다(기준정보 반영 뒤 재적재, T3-24).
     */
    public MasterDataAlertProvider snapshot() {
        return new MasterDataAlertProvider(query.snapshot(), clearHold, inverterEquipIds);
    }

    public AlertSettings settings() {
        Map<String, Object> values = new HashMap<>();
        // 운영 기준 시트에 행이 하나도 없으면 기본값(EmptyMasterDataDefaults, 11/18 결정)
        for (Map<String, Object> row : EmptyMasterDataDefaults.settingsOr(query.rows("settings"))) {
            values.put(String.valueOf(row.get("item")), row.get("value"));
        }
        return new AlertSettings(
                required(values, TAKT),
                (int) required(values, BF_CAPACITY),
                required(values, WARN),
                required(values, CRITICAL),
                required(values, CLEAR),
                Duration.ofMillis(Math.round(required(values, PERIOD) * 1000)),
                clearHold,
                required(values, CHARGE_ENTRY),
                optional(values, INSPECTION_STOP),   // "결정 필요"면 null (11/17 확인)
                optional(values, INSPECTION_RESTART),
                Duration.ofMillis(Math.round(required(values, COMM_LOST) * 1000)),
                agvStallAfter(values));
    }

    /** 선택값. 행이 없거나 숫자가 아니면 기본 20초 + 로그 (읽을 때마다 한 번, 판정 때마다는 아님) */
    private static Duration agvStallAfter(Map<String, Object> values) {
        Double seconds = optional(values, AGV_STALL);
        if (seconds == null) {
            log.info("운영 기준 '{}' 행이 없어 기본 {}초를 쓴다", AGV_STALL, DEFAULT_AGV_STALL.toSeconds());
            return DEFAULT_AGV_STALL;
        }
        return Duration.ofMillis(Math.round(seconds * 1000));
    }

    public AlertMasterData master() {
        if (query.isEmpty()) { // 빈 공장 시작: BF·AGV가 없어 정지 권고를 판단하지 않는다
            return AlertMasterData.empty(inverterEquipIds);
        }
        List<Map<String, Object>> zones = query.rows("zones");
        List<String> mainZones = zones.stream()
                .filter(z -> CONVEYOR.equals(z.get("zone_type")))
                .sorted(Comparator.comparingDouble(z -> number(z.get("seq")).orElse(Double.MAX_VALUE)))
                .map(z -> String.valueOf(z.get("zone_id")))
                .toList();
        String bfZone = zones.stream().filter(z -> BUFFER.equals(z.get("zone_type")))
                .map(z -> String.valueOf(z.get("zone_id"))).findFirst()
                .orElseThrow(() -> new IllegalStateException("구역 시트에 버퍼 구역이 없다"));
        Set<String> cells = new HashSet<>();
        Map<String, Double> cellCycles = new HashMap<>();
        for (Map<String, Object> z : zones) {
            if (CELL.equals(z.get("zone_type"))) {
                String id = String.valueOf(z.get("zone_id"));
                cells.add(id);
                number(z.get("cycle_sec")).ifPresent(c -> cellCycles.put(id, c)); // S4는 글자("사양별 셀과 같음")라 빠진다
            }
        }

        Map<String, List<String>> specCells = new LinkedHashMap<>();
        for (Map<String, Object> s : query.rows("specs")) {
            List<String> targets = new ArrayList<>();
            for (Object cell : List.of(String.valueOf(s.get("default_cell")), String.valueOf(s.get("overflow_cell")))) {
                if (cells.contains(cell) && !targets.contains(cell)) {
                    targets.add((String) cell); // CHASSIS의 "없음"은 셀이 아니라 빠진다
                }
            }
            specCells.put(String.valueOf(s.get("spec_code")), targets);
        }

        Map<String, Set<String>> cellEquipments = new HashMap<>();
        Set<String> equipIds = new HashSet<>();
        Set<String> nonMonitoredEquipIds = new HashSet<>();
        for (Map<String, Object> e : query.rows("equipment")) {
            String equipId = String.valueOf(e.get("equip_id"));
            equipIds.add(equipId);
            if (CHARGER.equals(e.get("equip_type"))) {
                nonMonitoredEquipIds.add(equipId);
            }
            String zone = String.valueOf(e.get("zone_id"));
            if (cells.contains(zone)) {
                cellEquipments.computeIfAbsent(zone, k -> new HashSet<>()).add(equipId);
            }
        }

        String bfStation = query.rows("stations").stream()
                .filter(st -> bfZone.equals(st.get("zone_id")) && BODY.equals(st.get("agv_kind")))
                .map(st -> String.valueOf(st.get("station_id"))).findFirst()
                .orElseThrow(() -> new IllegalStateException("스테이션 시트에 BF 차체 스테이션이 없다"));

        Map<String, String> nodeStations = new HashMap<>();
        for (Map<String, Object> n : query.rows("nodes")) {
            if (n.get("station_id") != null) {
                nodeStations.put(String.valueOf(n.get("node_id")), String.valueOf(n.get("station_id")));
            }
        }

        Map<String, Double> timeToBf = new HashMap<>();
        for (Map<String, Object> r : query.rows("route_matrix")) {
            if (bfStation.equals(r.get("to_station")) && BODY.equals(r.get("network"))) {
                timeEmpty(r).ifPresent(t -> timeToBf.put(String.valueOf(r.get("from_station")), t));
            }
        }

        Set<String> bodyAgvs = new HashSet<>();
        for (Map<String, Object> a : query.rows("agvs")) {
            if (BODY.equals(a.get("agv_kind"))) {
                bodyAgvs.add(String.valueOf(a.get("agv_id")));
            }
        }
        // 결품 판단 (T3-93): 사양 → 키트(키트 시트), 키트 하역 스테이션 → 셀(KIT_SUPPLY의 to_station을 셀로)
        Map<String, String> specKits = new HashMap<>();
        for (Map<String, Object> k : query.rows("kits")) {
            if (k.get("spec_code") != null && k.get("kit_code") != null) {
                specKits.put(String.valueOf(k.get("spec_code")), String.valueOf(k.get("kit_code")));
            }
        }
        Map<String, String> kitStationZones = new HashMap<>();
        for (Map<String, Object> st : query.rows("stations")) {
            if (KIT_DROPOFF.equals(st.get("station_type")) && cells.contains(st.get("zone_id"))) {
                kitStationZones.put(String.valueOf(st.get("station_id")), String.valueOf(st.get("zone_id")));
            }
        }
        AlertMasterData base = new AlertMasterData(mainZones, bfZone, bfStation, specCells, cellCycles, cellEquipments,
                nodeStations, timeToBf, bodyAgvs, inverterEquipIds, equipIds, nonMonitoredEquipIds,
                specKits, kitStationZones);
        return withAisleTimes(base, bfStation);
    }

    /**
     * 차체 통로망 노드마다 BF 출구까지 빈 차 시간, 간선마다 빈 차 시간을 더한다(T3-98, 복귀 중 AGV 위치).
     * 속도는 거리표 시간 열 이름에 적힌 값: 스테이션 노드(거리표)와 통로 노드(여기)가 같은 기준이어야 한다.
     * 열 이름에서 속도를 못 읽으면 가정하지 않고 통로 시간을 만들지 않는다(통로 위치는 위치 모름).
     */
    private AlertMasterData withAisleTimes(AlertMasterData base, String bfStation) {
        Optional<Double> speed = speedOfRouteMatrix(query.rows("route_matrix"));
        if (speed.isEmpty()) {
            log.warn("구간 거리표 시간 열 이름에서 빈 차 속도를 읽지 못해 통로 노드의 BF까지 시간을 만들지 않는다");
            return base;
        }
        double mps = speed.get();
        warnIfSettingDiffers(mps);
        String bfNode = query.rows("nodes").stream()
                .filter(n -> bfStation.equals(n.get("station_id")))
                .map(n -> String.valueOf(n.get("node_id"))).findFirst().orElse(null);
        // 차체 간선만, "역방향" 그래프: 간선 a→b 를 b→a 로 넣는다. BF 에서 이 그래프로 퍼지면 "각 노드 → BF" 거리가 된다 (T3-109)
        Map<String, Map<String, Double>> reverse = new HashMap<>();
        Map<String, Double> edgeTimes = new HashMap<>();
        for (Map<String, Object> e : query.rows("edges")) {
            Optional<Double> len = number(e.get("length_m"));
            if (!BODY.equals(e.get("network")) || len.isEmpty()) {
                continue;
            }
            String a = String.valueOf(e.get("from_node"));
            String b = String.valueOf(e.get("to_node"));
            reverse.computeIfAbsent(b, k -> new HashMap<>()).put(a, len.get()); // a→b 는 늘 갈 수 있다
            if (!ONE_WAY.equals(e.get("direction"))) {
                reverse.computeIfAbsent(a, k -> new HashMap<>()).put(b, len.get()); // 양방향이면 b→a 도
            }
            edgeTimes.put(AlertMasterData.edgeKey(a, b), Math.ceil(len.get() / mps)); // 올림: 길게 잡는 쪽
        }
        Map<String, Double> nodeTimes = new HashMap<>();
        if (bfNode != null) {
            shortestFrom(bfNode, reverse).forEach((node, m) -> nodeTimes.put(node, Math.ceil(m / mps)));
        }
        return base.withAisleTimes(nodeTimes, edgeTimes);
    }

    /** 거리표 행의 시간 열 이름("time_empty_s (1.2 m/s)")에서 속도를 읽는다. 없으면 empty */
    static Optional<Double> speedOfRouteMatrix(List<Map<String, Object>> rows) {
        for (Map<String, Object> r : rows) {
            for (String column : r.keySet()) {
                if (column.startsWith(TIME_EMPTY_PREFIX)) {
                    java.util.regex.Matcher m = SPEED_IN_COLUMN.matcher(column);
                    return m.find() ? Optional.of(Double.parseDouble(m.group(1))) : Optional.empty();
                }
            }
        }
        return Optional.empty();
    }

    /** 운영 기준 "AGV 무적재 속도"는 쓰지 않는다. 거리표 속도와 다르면 알 수 있게 경고만 남긴다 */
    private void warnIfSettingDiffers(double routeMatrixMps) {
        for (Map<String, Object> row : query.rows("settings")) {
            if (EMPTY_SPEED.equals(row.get("item"))) {
                number(row.get("value")).filter(v -> Math.abs(v - routeMatrixMps) > 1e-9).ifPresent(v -> log.warn(
                        "운영 기준 '{}' {} m/s가 구간 거리표 계산 속도 {} m/s와 다르다. 통로 노드 시간은 거리표 속도로 계산한다",
                        EMPTY_SPEED, v, routeMatrixMps));
            }
        }
    }

    /** start에서 graph 간선을 따라 각 노드까지 최단 거리(m). Dijkstra, 결정적(같은 거리면 노드 ID 순) */
    private static Map<String, Double> shortestFrom(String start, Map<String, Map<String, Double>> graph) {
        Map<String, Double> dist = new HashMap<>();
        java.util.PriorityQueue<Map.Entry<String, Double>> pq = new java.util.PriorityQueue<>(
                Map.Entry.<String, Double>comparingByValue().thenComparing(Map.Entry.comparingByKey()));
        dist.put(start, 0.0);
        pq.add(Map.entry(start, 0.0));
        while (!pq.isEmpty()) {
            Map.Entry<String, Double> cur = pq.poll();
            if (cur.getValue() > dist.get(cur.getKey()) + 1e-9) {
                continue; // 오래된 항목
            }
            for (Map.Entry<String, Double> next : graph.getOrDefault(cur.getKey(), Map.of()).entrySet()) {
                double nd = cur.getValue() + next.getValue();
                Double known = dist.get(next.getKey());
                if (known == null || nd < known - 1e-9) {
                    dist.put(next.getKey(), nd);
                    pq.add(Map.entry(next.getKey(), nd));
                }
            }
        }
        return dist;
    }

    private static Optional<Double> timeEmpty(Map<String, Object> row) {
        return row.entrySet().stream()
                .filter(e -> e.getKey().startsWith(TIME_EMPTY_PREFIX))
                .findFirst()
                .flatMap(e -> number(e.getValue()));
    }

    private static double required(Map<String, Object> values, String item) {
        return number(values.get(item)).orElseThrow(() -> new IllegalStateException(
                "운영 기준 시트에 '" + item + "' 숫자 값이 없다 (정지 권고 계산에 필요)"));
    }

    private static Double optional(Map<String, Object> values, String item) {
        return number(values.get(item)).orElse(null);
    }

    /** 숫자면 그 값. "결정 필요" 같은 글자나 빈 값이면 empty */
    private static Optional<Double> number(Object value) {
        if (value instanceof Number n) {
            return Optional.of(n.doubleValue());
        }
        return Optional.empty();
    }
}
