package com.sfaas3.team3.masterdata.service;

import com.sfaas3.team3.masterdata.domain.EmptyMasterDataDefaults;
import com.sfaas3.team3.tracking.domain.KitPolicy;
import com.sfaas3.team3.tracking.domain.MasterData;
import com.sfaas3.team3.tracking.domain.StepDef;
import com.sfaas3.team3.tracking.service.MasterDataProvider;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Service;

/**
 * M8(수집·실적)용 기준정보. 공용 조회 서비스(MasterDataQueryService)로 읽은 시트를 M8의 MasterData로 바꾼다.
 * M8은 HTTP 없이 tracking.service.MasterDataProvider 인터페이스로 부른다.
 *
 * <p>매핑 규칙은 T3-8 decision D-042(JsonMasterDataProvider)와 같다. 출처만 JSON 파일 → 공용 조회 서비스로 바뀐다.
 * <ul>
 *   <li>설비 ID = 설비 시트 equip_id, AGV ID = AGV 시트 agv_id, 사양 코드 = 사양 시트 spec_code,
 *       키트 코드 = 키트 시트 kit_code (T3-47)</li>
 *   <li>공정 = 라우팅 시트(seq 순서). 셀 행("사양 시트의 셀 (S1~S4)")은 사양 시트의 default_cell·overflow_cell 중
 *       구역 시트 zone_type이 "셀"인 구역으로 펼쳐 같은 seq에 둔다. 시작 = has_start_time, 판정 = has_result가 "예"로 시작</li>
 *   <li>라인 구역(line/{zone_id}/status를 보내는 구역) = 라우팅에서 BF까지(IN, M1~M5, BF. 계약 2장, D-033)</li>
 *   <li>통신 끊김 판정 시간 = 운영 기준 시트 item "통신 끊김 판정 시간"의 value, unit은 "초"여야 한다(D-032)</li>
 *   <li>설비 → 구역 = 설비 시트 equip_id → zone_id, 키트 재고 기준 = 재고 기준 시트 행(정수만) (T3-64)</li>
 * </ul>
 *
 * <p>@Primary: T3-8의 TrackingConfig가 같은 타입의 임시 빈(JsonMasterDataProvider)을 만들어도 이것이 주입된다.
 * 두 브랜치를 합칠 때 그 임시 빈을 지운다(D-042 "M7이 생기면 이 빈만 바꾼다").
 */
@Service
@Primary
public class MasterDataTrackingProvider implements MasterDataProvider {

    static final String COMM_LOST_ITEM = "통신 끊김 판정 시간";
    static final String COMM_LOST_UNIT = "초";
    static final String LAST_LINE_ZONE = "BF";
    static final String CELL_ROW_PREFIX = "사양 시트의 셀";
    static final String CELL_ZONE_TYPE = "셀";
    static final String YES = "예";

    private final MasterDataQueryService query;

    public MasterDataTrackingProvider(MasterDataQueryService query) {
        this.query = query;
    }

    /**
     * 지금 버전 하나에서 읽는다(시트마다 따로 읽다가 그 사이 반영이 끼면 두 버전이 섞인다). 시작할 때와 기준정보 반영 뒤
     * (TrackingMasterDataReloader) 부른다.
     */
    @Override
    public MasterData load() {
        return new MasterDataTrackingProvider(query.snapshot()).read();
    }

    private MasterData read() {
        if (query.isEmpty()) { // 빈 공장 시작: 설비·AGV·공정 0개. 모든 메시지는 UNKNOWN_ID로 거부된다
            return new MasterData(Set.of(), Set.of(), Set.of(), Set.of(), Set.of(), List.of(), commLostAfter());
        }
        List<Map<String, Object>> routing = query.rows("routing");
        List<Map<String, Object>> equipment = query.rows("equipment");
        List<Map<String, Object>> stations = query.rows("stations");
        if (routing.isEmpty() || equipment.isEmpty()) {
            throw new IllegalStateException("기준정보가 적재되지 않았다(라우팅·설비 시트가 비었다). "
                    + "ontrack.master-data.enabled·dir 설정과 시작 로그를 확인한다");
        }
        List<StepDef> steps = steps(routing);
        return new MasterData(
                column(equipment, "equip_id"),
                lineZones(steps),
                column(query.rows("agvs"), "agv_id"),
                column(query.rows("specs"), "spec_code"),
                column(query.rows("kits"), "kit_code"), // 키트 시트 (T3-47)
                steps,
                commLostAfter(),
                equipZones(equipment),
                kitPolicies(),
                stationZones(stations),
                equipment.stream().filter(row -> "충전기".equals(row.get("equip_type")))
                        .map(row -> text(row, "equip_id")).collect(java.util.stream.Collectors.toSet()));
    }

    /** 스테이션 시트 station_id → zone_id (T3-71). 공급 작업의 to_station을 셀 구역으로 바꾼다. */
    private static Map<String, String> stationZones(List<Map<String, Object>> stations) {
        Map<String, String> zones = new LinkedHashMap<>();
        for (Map<String, Object> row : stations) {
            zones.put(text(row, "station_id"), text(row, "zone_id"));
        }
        return zones;
    }

    /**
     * 설비 시트 equip_id → zone_id (T3-64). 키트 이벤트를 보낸 설비의 셀을 찾는다.
     * zone_id가 빈 설비는 넣지 않는다: 그 설비의 키트 이벤트만 거부되고 나머지 M8은 그대로 돈다.
     */
    private static Map<String, String> equipZones(List<Map<String, Object>> equipment) {
        Map<String, String> zones = new LinkedHashMap<>();
        for (Map<String, Object> r : equipment) {
            if (r.get("zone_id") instanceof String zone && !zone.isBlank()) {
                zones.put(text(r, "equip_id"), zone);
            }
        }
        return zones;
    }

    /** 재고 기준 시트 (T3-64). 수량은 정수여야 한다(시뮬레이터 stock이 정수) */
    private List<KitPolicy> kitPolicies() {
        return query.rows("inventory_policy").stream()
                .map(r -> new KitPolicy(text(r, "zone_id"), text(r, "kit_code"), integer(r, "init_stock"),
                        integer(r, "max_stock"), integer(r, "reorder_point")))
                .toList();
    }

    private static int integer(Map<String, Object> row, String column) {
        if (!(row.get(column) instanceof Number n) || n.doubleValue() != Math.rint(n.doubleValue())) {
            throw new IllegalStateException("기준정보 재고 기준 " + column + " 값이 정수가 아니다: " + row.get(column));
        }
        return n.intValue();
    }

    private List<StepDef> steps(List<Map<String, Object>> routing) {
        Set<String> cells = cells();
        List<StepDef> steps = new ArrayList<>();
        for (Map<String, Object> row : routing) {
            int seq = ((Number) row.get("seq")).intValue();
            String zoneId = text(row, "zone_id");
            boolean hasStart = yes(row.get("has_start_time"));
            boolean hasJudgment = yes(row.get("has_result"));
            if (zoneId.startsWith(CELL_ROW_PREFIX)) {
                cells.forEach(cell -> steps.add(new StepDef(seq, cell, hasStart, hasJudgment)));
            } else {
                steps.add(new StepDef(seq, zoneId, hasStart, hasJudgment));
            }
        }
        return steps; // MasterData가 seq → stepId 순서로 정렬한다(D-031)
    }

    /** 사양 시트의 기본·넘침 셀 중 구역 시트에서 셀인 것. CHASSIS의 "없음"은 여기서 걸러진다 */
    private Set<String> cells() {
        Set<String> cellZones = new TreeSet<>();
        for (Map<String, Object> zone : query.rows("zones")) {
            if (CELL_ZONE_TYPE.equals(zone.get("zone_type"))) {
                cellZones.add(text(zone, "zone_id"));
            }
        }
        Set<String> cells = new TreeSet<>();
        for (Map<String, Object> spec : query.rows("specs")) {
            for (String column : List.of("default_cell", "overflow_cell")) {
                if (spec.get(column) instanceof String cell && cellZones.contains(cell)) {
                    cells.add(cell);
                }
            }
        }
        return cells;
    }

    private static Set<String> lineZones(List<StepDef> steps) {
        int lastSeq = steps.stream()
                .filter(s -> s.stepId().equals(LAST_LINE_ZONE))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("라우팅 시트에 " + LAST_LINE_ZONE + " 공정이 없다"))
                .seq();
        Set<String> zones = new LinkedHashSet<>();
        steps.stream()
                .filter(s -> s.seq() <= lastSeq)
                .sorted((a, b) -> Integer.compare(a.seq(), b.seq()))
                .forEach(s -> zones.add(s.stepId()));
        return zones;
    }

    private Duration commLostAfter() {
        // 운영 기준 시트에 행이 하나도 없으면 기본값(EmptyMasterDataDefaults, 11/18 결정)
        Map<String, Object> row = EmptyMasterDataDefaults.settingsOr(query.rows("settings")).stream()
                .filter(r -> COMM_LOST_ITEM.equals(r.get("item")))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("운영 기준 시트에 '" + COMM_LOST_ITEM + "' 행이 없다"));
        if (!COMM_LOST_UNIT.equals(row.get("unit"))) {
            throw new IllegalStateException("운영 기준 '" + COMM_LOST_ITEM + "'의 단위가 " + COMM_LOST_UNIT
                    + "가 아니다: " + row.get("unit"));
        }
        if (!(row.get("value") instanceof Number value) || value.doubleValue() <= 0) {
            throw new IllegalStateException("운영 기준 '" + COMM_LOST_ITEM + "' 값은 0보다 큰 숫자(초)여야 한다: "
                    + row.get("value"));
        }
        // 초 → Duration. 소수 초는 밀리초까지 (예: 2.5초 = 2500ms)
        long millis = new BigDecimal(value.toString()).movePointRight(3).longValue();
        return Duration.ofMillis(millis);
    }

    private static Set<String> column(List<Map<String, Object>> rows, String column) {
        Set<String> values = new LinkedHashSet<>();
        rows.forEach(r -> values.add(text(r, column)));
        return values;
    }

    private static String text(Map<String, Object> row, String column) {
        if (!(row.get(column) instanceof String s)) {
            throw new IllegalStateException("기준정보 " + column + " 값이 문자열이 아니다: " + row.get(column));
        }
        return s;
    }

    /** 시트 값은 "예", "예 (OK/NG)", "아니오" */
    private static boolean yes(Object value) {
        return value instanceof String s && s.startsWith(YES);
    }
}
