package com.sfaas3.team3.tracking.repository;

import com.sfaas3.team3.tracking.domain.MasterData;
import com.sfaas3.team3.tracking.domain.StepDef;
import com.sfaas3.team3.tracking.service.MasterDataProvider;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 기준정보 JSON(docs/design/master-data/*.json, tools/master-data/xlsx2json.py가 만든 파일)을 읽는 임시 구현.
 * M7(기준정보 DB·API)이 생기면 바꾼다 (decision D-042). 파일 형식: {"sheet", "columns", "rows": [{열: 값}]}
 */
public class JsonMasterDataProvider implements MasterDataProvider {

    /** 운영 기준 시트의 항목 이름 */
    static final String COMM_LOST_ITEM = "통신 끊김 판정 시간";
    /** 라인 status를 보내는 구역은 라우팅에서 이 공정까지다 (IN, M1~M5, BF. 인터페이스 계약 2장) */
    static final String LAST_LINE_ZONE = "BF";
    /** 라우팅 시트에서 셀 공정은 한 줄로 적혀 있다 ("사양 시트의 셀 (S1~S4)") */
    private static final String CELL_ROW_PREFIX = "사양 시트의 셀";
    /** 구역 시트의 셀 구역 종류 */
    private static final String CELL_ZONE_TYPE = "셀";

    private final Path dir;
    private final JsonMapper mapper = JsonMapper.builder().build();

    public JsonMasterDataProvider(Path dir) {
        this.dir = dir;
    }

    @Override
    public MasterData load() {
        if (!Files.isDirectory(dir)) {
            throw new IllegalStateException("기준정보 폴더가 없다: " + dir.toAbsolutePath()
                    + " (MASTER_DATA_DIR 확인)");
        }
        List<StepDef> steps = steps();
        return new MasterData(
                column("equipment", "equip_id"),
                lineZones(steps),
                column("agvs", "agv_id"),
                column("specs", "spec_code"),
                column("kits", "kit_code"), // 키트 시트 (T3-47)
                steps,
                commLostAfter(),
                Map.of(),
                List.of(),
                stationZones(),
                nonMonitoredEquipIds());
    }

    private Set<String> nonMonitoredEquipIds() {
        Set<String> ids = new LinkedHashSet<>();
        for (JsonNode row : rows("equipment")) {
            JsonNode type = row.get("equip_type");
            if (type != null && "충전기".equals(type.asString())) {
                ids.add(row.get("equip_id").asString());
            }
        }
        return ids;
    }

    private Map<String, String> stationZones() {
        Map<String, String> zones = new LinkedHashMap<>();
        for (JsonNode row : rows("stations")) {
            zones.put(row.get("station_id").asString(), row.get("zone_id").asString());
        }
        return zones;
    }

    private List<StepDef> steps() {
        Set<String> cells = cells();
        List<StepDef> steps = new ArrayList<>();
        for (JsonNode row : rows("routing")) {
            int seq = row.get("seq").asInt();
            String zoneId = row.get("zone_id").asString();
            boolean hasStart = yes(row.get("has_start_time"));
            boolean hasJudgment = yes(row.get("has_result"));
            if (zoneId.startsWith(CELL_ROW_PREFIX)) {
                // 셀은 사양마다 다르므로 사양 시트의 기본·넘침 셀을 모두 같은 seq로 둔다
                cells.forEach(cell -> steps.add(new StepDef(seq, cell, hasStart, hasJudgment)));
            } else {
                steps.add(new StepDef(seq, zoneId, hasStart, hasJudgment));
            }
        }
        return steps;
    }

    /**
     * 사양 시트의 default_cell·overflow_cell 중 구역 시트에서 셀(zone_type "셀")인 것.
     * CHASSIS는 셀이 없어 "없음"으로 적혀 있으므로 구역 시트로 걸러 낸다.
     */
    private Set<String> cells() {
        Set<String> cellZones = new TreeSet<>();
        for (JsonNode row : rows("zones")) {
            if (CELL_ZONE_TYPE.equals(row.get("zone_type").asString())) {
                cellZones.add(row.get("zone_id").asString());
            }
        }
        Set<String> cells = new TreeSet<>();
        for (JsonNode row : rows("specs")) {
            for (String column : List.of("default_cell", "overflow_cell")) {
                JsonNode cell = row.get(column);
                if (cell != null && !cell.isNull() && cellZones.contains(cell.asString())) {
                    cells.add(cell.asString());
                }
            }
        }
        return cells;
    }

    private static Set<String> lineZones(List<StepDef> steps) {
        int lastSeq = steps.stream()
                .filter(s -> s.stepId().equals(LAST_LINE_ZONE))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("라우팅에 " + LAST_LINE_ZONE + "가 없다"))
                .seq();
        Set<String> zones = new LinkedHashSet<>();
        steps.stream().filter(s -> s.seq() <= lastSeq).forEach(s -> zones.add(s.stepId()));
        return zones;
    }

    private Duration commLostAfter() {
        for (JsonNode row : rows("settings")) {
            if (COMM_LOST_ITEM.equals(row.get("item").asString())) {
                return Duration.ofSeconds(row.get("value").asInt()); // 단위: 초
            }
        }
        throw new IllegalStateException("운영 기준에 '" + COMM_LOST_ITEM + "'이 없다");
    }

    private Set<String> column(String sheet, String column) {
        Set<String> values = new LinkedHashSet<>();
        for (JsonNode row : rows(sheet)) {
            values.add(row.get(column).asString());
        }
        return values;
    }

    private Collection<JsonNode> rows(String sheet) {
        Path file = dir.resolve(sheet + ".json");
        return mapper.readTree(file.toFile()).get("rows").values();
    }

    /** 시트 값은 "예", "예 (OK/NG)", "아니오" */
    private static boolean yes(JsonNode value) {
        return value != null && !value.isNull() && value.asString().startsWith("예");
    }
}
