package com.sfaas3.team3.masterdata.service;

import com.sfaas3.team3.masterdata.domain.MasterDataError;
import com.sfaas3.team3.masterdata.domain.MasterDataSet;
import com.sfaas3.team3.masterdata.domain.MasterDataSheets;
import com.sfaas3.team3.masterdata.domain.RowNumbers;
import com.sfaas3.team3.masterdata.domain.SheetData;
import com.sfaas3.team3.masterdata.domain.SheetSpec;
import com.sfaas3.team3.masterdata.repository.MasterDataFileReader;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 기준정보 전체 검사: 파일 형식(MasterDataFileReader) → 시트별 키 → 시트 사이 참조. 오류를 모두 모은다.
 *
 * <p>규칙의 원본은 tools/master-data/test_master_data.py다. 두 곳의 규칙이 어긋나지 않게 같이 고친다.
 * 거기 없는 규칙(제안 키, 라우팅 예·아니오 값, 통신 끊김 판정 시간)은 docs/design/master-data-load.md 2·3장에 적었다.
 */
public class MasterDataValidator {

    /**
     * 시트에서 아직 정리하지 않은 칸. test_master_data.py의 KNOWN_GAPS와 같다.
     * 목록에 없는 새 빈틈은 오류다. 시트를 고쳐 빈틈이 없어지면 여기서도 지운다(없어진 것은 오류로 보지 않는다).
     */
    static final Map<String, Set<String>> KNOWN_GAPS = Map.of(
            "equipment.zone_id", Set.of("Q-CV1:Q1~Q3"),
            "tags.equip_id", Set.of("S2~S4-EQ1/EQ2", "S1~S4 (도킹 자리)", "메인 라인 (M1~M5)",
                    "BF, S1~S4, Q1~Q3, M1~M5", "IN", "S1~S4 설비 ②", "Q1~Q3"),
            "routes.station", Set.of("R-C01", "R-C02"),
            "routing.zone_id", Set.of("사양 시트의 셀 (S1~S4)"),
            "specs.cell", Set.of("CHASSIS"));

    /** 시트 사이 검사에 쓰는 열. 없으면 그 파일만 오류로 알리고 참조 검사는 하지 않는다. */
    static final Map<String, List<String>> REQUIRED_COLUMNS = Map.ofEntries(
            Map.entry("zones.json", List.of("zone_id")),
            Map.entry("stations.json", List.of("station_id", "zone_id", "node_id", "equip_id")),
            Map.entry("nodes.json", List.of("node_id", "network", "station_id")),
            Map.entry("edges.json", List.of("from_node", "to_node", "network", "length_m", "direction")),
            Map.entry("route_matrix.json", List.of("from_station", "to_station", "node_path")),
            Map.entry("equipment.json", List.of("equip_id", "zone_id")),
            Map.entry("tags.json", List.of("equip_id", "item")),
            Map.entry("agvs.json", List.of("agv_id", "home_station", "charge_zone", "battery_low_pct", "battery_full_pct")),
            Map.entry("routes.json", List.of("route_id", "from_station", "to_station")),
            Map.entry("routing.json", List.of("seq", "zone_id", "has_start_time", "has_result")),
            Map.entry("specs.json", List.of("spec_code", "default_cell", "overflow_cell", "ratio")),
            Map.entry("kits.json", List.of("kit_code", "spec_code")),
            Map.entry("inventory_policy.json", List.of("zone_id", "kit_code", "init_stock", "max_stock", "reorder_point")),
            Map.entry("codes.json", List.of("code_group", "code")),
            Map.entry("settings.json", List.of("item", "value", "unit")),
            Map.entry("production_plan.json", List.of("plan_id", "seq", "spec", "qty")));

    /** 간선 방향 허용값 (T3-109). 단방향은 from_node → to_node 로만 다닌다 */
    static final String ONE_WAY = "단방향";
    static final Set<String> DIRECTIONS = Set.of("양방향", ONE_WAY);

    /** 라우팅의 예·아니오 칸 허용값. M8이 START 유무·판정 유무로 읽는다(T3-8 D-020, StepDef). */
    static final Set<String> HAS_START_TIME = Set.of("예", "아니오");
    static final Set<String> HAS_RESULT = Set.of("예 (OK/NG)", "아니오");
    /** M8 통신 끊김 판정 시간(T3-8 D-032, MasterData.commLostAfter) */
    static final String COMM_LOST_ITEM = "통신 끊김 판정 시간";

    private final MasterDataFileReader reader;

    public MasterDataValidator(MasterDataFileReader reader) {
        this.reader = reader;
    }

    public MasterDataCheck check(Path dir) {
        MasterDataFileReader.ReadResult read = reader.read(dir);
        return check(read.data(), read.errors(), RowNumbers.SEQUENTIAL);
    }

    /**
     * 이미 읽은 기준정보를 검사한다. Excel 업로드(MasterDataImportService)가 JSON 폴더와 같은 규칙을 쓰려고 부른다.
     *
     * @param data       읽은 시트들. 읽지 못한 시트는 빠져 있다(그러면 시트 사이 검사는 하지 않는다)
     * @param readErrors 읽으면서 나온 오류. 그대로 결과 앞에 둔다
     * @param rowNumbers 이 검사기가 만드는 오류에 적을 행 번호(Excel이면 실제 행 번호)
     */
    public MasterDataCheck check(MasterDataSet data, List<MasterDataError> readErrors, RowNumbers rowNumbers) {
        List<MasterDataError> errors = new ArrayList<>(readErrors);
        boolean canCrossCheck = data.files().size() == MasterDataSheets.ALL.size();
        for (SheetSpec spec : MasterDataSheets.ALL) {
            if (data.has(spec.file())) {
                SheetData sheet = data.sheet(spec.file());
                checkSheetName(spec, sheet, errors);
                canCrossCheck &= checkColumns(sheet, errors);
                checkKeys(spec, sheet, errors, rowNumbers);
            }
        }
        if (canCrossCheck) {
            new CrossCheck(data, errors, rowNumbers).run();
        }
        return new MasterDataCheck(data, errors);
    }

    private static void checkSheetName(SheetSpec spec, SheetData sheet, List<MasterDataError> errors) {
        if (!spec.sheetName().equals(sheet.sheet())) {
            errors.add(MasterDataError.ofFile(sheet.file(), sheet.sheet(), "sheet",
                    "시트 이름이 다르다. 기대값 '" + spec.sheetName() + "'"));
        }
    }

    private static boolean checkColumns(SheetData sheet, List<MasterDataError> errors) {
        List<String> missing = REQUIRED_COLUMNS.getOrDefault(sheet.file(), List.of()).stream()
                .filter(c -> !sheet.columns().contains(c)).toList();
        if (!missing.isEmpty()) {
            errors.add(MasterDataError.ofFile(sheet.file(), sheet.sheet(), "columns", "필수 열이 없다: " + missing));
        }
        return missing.isEmpty();
    }

    /** 키가 비었거나 겹치는 행. 겹치면 뒤에 나온 행에 앞 행 번호를 적는다. */
    private static void checkKeys(SheetSpec spec, SheetData sheet, List<MasterDataError> errors, RowNumbers rowNumbers) {
        Map<String, Integer> firstRow = new HashMap<>();
        List<Map<String, Object>> rows = sheet.rows();
        for (int i = 0; i < rows.size(); i++) {
            Map<String, Object> row = rows.get(i);
            int rowNo = rowNumbers.of(sheet.file(), i + 1);
            String key = spec.keyOf(row);
            if (key == null) {
                for (String col : spec.keyColumns()) {
                    if (blankKeyPart(row.get(col))) {
                        errors.add(new MasterDataError(sheet.file(), sheet.sheet(), rowNo, null, col,
                                "키 값이 없다(빈칸이거나 문자열·정수가 아님)"));
                    }
                }
                continue;
            }
            Integer prev = firstRow.putIfAbsent(key, rowNo);
            if (prev != null) {
                errors.add(new MasterDataError(sheet.file(), sheet.sheet(), rowNo, key, String.join("+", spec.keyColumns()),
                        "키가 겹친다(" + prev + "행과 같음)" + (spec.unorderedPair() ? ". 양방향이라 순서는 보지 않는다" : "")));
            }
        }
    }

    private static boolean blankKeyPart(Object v) {
        if (v instanceof String s) {
            return s.isBlank();
        }
        return !(v instanceof Integer || v instanceof Long);
    }

    /** 시트 사이 참조와 값 범위. 16개 파일을 모두 읽고 필수 열이 있을 때만 한다. */
    private static final class CrossCheck {

        private final MasterDataSet data;
        private final List<MasterDataError> errors;
        private final RowNumbers rowNumbers;
        private final Map<String, Map<String, Object>> zones;
        private final Map<String, Map<String, Object>> stations;
        private final Map<String, Map<String, Object>> nodes;
        private final Map<String, Map<String, Object>> equipment;
        private final Map<String, Map<String, Object>> specs;
        private final Map<String, Map<String, Object>> kits;

        CrossCheck(MasterDataSet data, List<MasterDataError> errors, RowNumbers rowNumbers) {
            this.data = data;
            this.errors = errors;
            this.rowNumbers = rowNumbers;
            this.zones = index("zones.json", "zone_id");
            this.stations = index("stations.json", "station_id");
            this.nodes = index("nodes.json", "node_id");
            this.equipment = index("equipment.json", "equip_id");
            this.specs = index("specs.json", "spec_code");
            this.kits = index("kits.json", "kit_code");
        }

        private Map<String, Map<String, Object>> index(String file, String key) {
            Map<String, Map<String, Object>> map = new HashMap<>();
            for (Map<String, Object> r : data.rows(file)) {
                if (r.get(key) instanceof String id && !id.isBlank()) {
                    map.putIfAbsent(id, r);
                }
            }
            return map;
        }

        void run() {
            stations();
            nodes();
            edges();
            routeMatrix();
            equipmentZone();
            tagEquipment();
            agvs();
            routes();
            routing();
            specs();
            kitsInventoryPlan();
            settings();
        }

        // ---------- 규칙 (test_master_data.py ReferenceTest와 같은 순서) ----------

        private void stations() {
            forEachRow("stations.json", (row, at) -> {
                ref(at, row, "zone_id", zones, "zones.json");
                ref(at, row, "node_id", nodes, "nodes.json");
                if (row.get("equip_id") != null) {
                    ref(at, row, "equip_id", equipment, "equipment.json");
                }
            });
        }

        private void nodes() {
            Set<String> linked = new HashSet<>();
            forEachRow("nodes.json", (row, at) -> {
                Object sid = row.get("station_id");
                if (sid == null) {
                    return;
                }
                linked.add(String.valueOf(sid));
                Map<String, Object> st = stations.get(String.valueOf(sid));
                if (st == null) {
                    at.error("station_id", "없는 값 " + sid + " (stations.json에 없음)");
                } else if (!Objects.equals(st.get("node_id"), row.get("node_id"))) {
                    at.error("station_id", "스테이션 " + sid + "의 node_id가 이 노드가 아니다(" + st.get("node_id") + ")");
                }
            });
            forEachRow("stations.json", (row, at) -> {
                if (row.get("station_id") instanceof String sid && !linked.contains(sid)) {
                    at.error("station_id", "이 스테이션을 가리키는 노드가 없다(nodes.json station_id)");
                }
            });
        }

        private void edges() {
            forEachRow("edges.json", (row, at) -> {
                Map<String, Object> from = ref(at, row, "from_node", nodes, "nodes.json");
                Map<String, Object> to = ref(at, row, "to_node", nodes, "nodes.json");
                if (from != null && !Objects.equals(row.get("network"), from.get("network"))) {
                    at.error("network", "from_node " + row.get("from_node") + "의 통로망(" + from.get("network") + ")과 다르다");
                }
                if (to != null && !Objects.equals(row.get("network"), to.get("network"))) {
                    at.error("network", "to_node " + row.get("to_node") + "의 통로망(" + to.get("network") + ")과 다르다");
                }
                Double len = number(at, row, "length_m");
                if (len != null && len <= 0) {
                    at.error("length_m", "0보다 커야 한다: " + len);
                }
                oneOf(at, row, "direction", DIRECTIONS); // T3-109
            });
        }

        private void routeMatrix() {
            Set<String> edgeSet = new HashSet<>();    // 모든 간선, 순서 무관
            Set<String> oneWayPairs = new HashSet<>(); // 단방향 간선, 순서 무관
            Set<String> oneWayForward = new HashSet<>(); // 단방향 간선이 허용하는 방향 "from→to"
            for (Map<String, Object> e : data.rows("edges.json")) {
                edgeSet.add(pair(e.get("from_node"), e.get("to_node")));
                if (ONE_WAY.equals(e.get("direction"))) {
                    oneWayPairs.add(pair(e.get("from_node"), e.get("to_node")));
                    oneWayForward.add(e.get("from_node") + "→" + e.get("to_node"));
                }
            }
            forEachRow("route_matrix.json", (row, at) -> {
                Map<String, Object> from = ref(at, row, "from_station", stations, "stations.json");
                Map<String, Object> to = ref(at, row, "to_station", stations, "stations.json");
                if (!(row.get("node_path") instanceof String text) || text.isBlank()) {
                    at.error("node_path", "값이 없다");
                    return;
                }
                List<String> path = Arrays.stream(text.split("→")).map(String::trim).toList();
                if (from != null && !Objects.equals(from.get("node_id"), path.get(0))) {
                    at.error("node_path", "시작 노드 " + path.get(0) + "가 출발 스테이션의 노드(" + from.get("node_id") + ")가 아니다");
                }
                if (to != null && !Objects.equals(to.get("node_id"), path.get(path.size() - 1))) {
                    at.error("node_path", "끝 노드 " + path.get(path.size() - 1) + "가 도착 스테이션의 노드(" + to.get("node_id") + ")가 아니다");
                }
                for (int i = 0; i + 1 < path.size(); i++) {
                    String a = path.get(i);
                    String b = path.get(i + 1);
                    if (!edgeSet.contains(pair(a, b))) {
                        at.error("node_path", a + " - " + b + " 간선이 없다(edges.json)");
                    } else if (oneWayPairs.contains(pair(a, b)) && !oneWayForward.contains(a + "→" + b)) {
                        // 양방향은 순서 무관(지금처럼), 단방향은 from→to 로만 지날 수 있다 (T3-109)
                        at.error("node_path", a + " → " + b + "가 단방향 간선(" + b + " → " + a + ")을 거꾸로 지난다(edges.json)");
                    }
                }
            });
        }

        private void equipmentZone() {
            forEachRow("equipment.json", (row, at) -> {
                Object zone = row.get("zone_id");
                if (!zones.containsKey(String.valueOf(zone))
                        && !known("equipment.zone_id", row.get("equip_id") + ":" + zone)) {
                    at.error("zone_id", missing(zone, "zones.json"));
                }
            });
        }

        private void tagEquipment() {
            forEachRow("tags.json", (row, at) -> {
                Object eq = row.get("equip_id");
                if (!equipment.containsKey(String.valueOf(eq)) && !known("tags.equip_id", String.valueOf(eq))) {
                    at.error("equip_id", missing(eq, "equipment.json"));
                }
            });
        }

        private void agvs() {
            forEachRow("agvs.json", (row, at) -> {
                ref(at, row, "home_station", stations, "stations.json");
                ref(at, row, "charge_zone", zones, "zones.json");
                Double low = number(at, row, "battery_low_pct");
                Double full = number(at, row, "battery_full_pct");
                if (low != null && full != null && low >= full) {
                    at.error("battery_low_pct", "battery_full_pct(" + full + ")보다 작아야 한다: " + low);
                }
            });
        }

        private void routes() {
            forEachRow("routes.json", (row, at) -> {
                if (known("routes.station", String.valueOf(row.get("route_id")))) {
                    return;
                }
                ref(at, row, "from_station", stations, "stations.json");
                ref(at, row, "to_station", stations, "stations.json");
            });
        }

        private void routing() {
            forEachRow("routing.json", (row, at) -> {
                Object seq = row.get("seq");
                if (!(seq instanceof Integer n) || n != at.index) {
                    at.error("seq", "1부터 빈틈없이 늘어야 한다(" + at.index + " 기대, 값 " + seq + ")");
                }
                Object zone = row.get("zone_id");
                if (!zones.containsKey(String.valueOf(zone)) && !known("routing.zone_id", String.valueOf(zone))) {
                    at.error("zone_id", missing(zone, "zones.json"));
                }
                oneOf(at, row, "has_start_time", HAS_START_TIME);
                oneOf(at, row, "has_result", HAS_RESULT);
            });
        }

        private void specs() {
            double sum = 0;
            boolean allNumbers = true;
            for (Map<String, Object> row : data.rows("specs.json")) {
                if (row.get("ratio") instanceof Number n) {
                    sum += n.doubleValue();
                } else {
                    allNumbers = false;
                }
            }
            forEachRow("specs.json", (row, at) -> {
                number(at, row, "ratio");
                String code = String.valueOf(row.get("spec_code"));
                boolean cellsKnown = zones.containsKey(String.valueOf(row.get("default_cell")))
                        && zones.containsKey(String.valueOf(row.get("overflow_cell")));
                if (!cellsKnown && !known("specs.cell", code)) {
                    if (!zones.containsKey(String.valueOf(row.get("default_cell")))) {
                        at.error("default_cell", missing(row.get("default_cell"), "zones.json"));
                    }
                    if (!zones.containsKey(String.valueOf(row.get("overflow_cell")))) {
                        at.error("overflow_cell", missing(row.get("overflow_cell"), "zones.json"));
                    }
                }
            });
            if (allNumbers && Math.abs(sum - 1.0) > 1e-6) {
                SheetData s = data.sheet("specs.json");
                errors.add(MasterDataError.ofFile(s.file(), s.sheet(), "ratio", "사양 비율의 합이 1이 아니다: " + sum));
            }
        }

        private void kitsInventoryPlan() {
            forEachRow("kits.json", (row, at) -> ref(at, row, "spec_code", specs, "specs.json"));
            forEachRow("inventory_policy.json", (row, at) -> {
                ref(at, row, "zone_id", zones, "zones.json");
                ref(at, row, "kit_code", kits, "kits.json");
                Double reorder = number(at, row, "reorder_point");
                Double init = number(at, row, "init_stock");
                Double max = number(at, row, "max_stock");
                if (reorder != null && init != null && reorder > init) {
                    at.error("reorder_point", "init_stock(" + init + ") 이하여야 한다: " + reorder);
                }
                if (init != null && max != null && init > max) {
                    at.error("init_stock", "max_stock(" + max + ") 이하여야 한다: " + init);
                }
            });
            forEachRow("production_plan.json", (row, at) -> {
                ref(at, row, "spec", specs, "specs.json");
                Object qty = row.get("qty");
                if (!(qty instanceof Integer || qty instanceof Long)) {
                    at.error("qty", "정수가 아니다: " + qty);
                } else if (((Number) qty).longValue() < 1) {
                    at.error("qty", "1 이상이어야 한다: " + qty);
                }
            });
        }

        private void settings() {
            SheetData s = data.sheet("settings.json");
            for (int i = 0; i < s.rows().size(); i++) {
                Map<String, Object> row = s.rows().get(i);
                if (COMM_LOST_ITEM.equals(row.get("item"))) {
                    At at = new At(s, i + 1, COMM_LOST_ITEM);
                    Double sec = number(at, row, "value");
                    if (sec != null && sec <= 0) {
                        at.error("value", "0보다 커야 한다: " + sec);
                    }
                    if (!"초".equals(row.get("unit"))) {
                        at.error("unit", "단위가 '초'가 아니다: " + row.get("unit"));
                    }
                    return;
                }
            }
            errors.add(MasterDataError.ofFile(s.file(), s.sheet(), "item", "'" + COMM_LOST_ITEM + "' 행이 없다(M8이 쓴다)"));
        }

        // ---------- 도우미 ----------

        /** 행 위치(파일·시트·행 번호·키). 오류를 이 위치로 남긴다. */
        private final class At {
            final SheetData sheet;
            /** rows 안의 순서(1부터). 라우팅 seq 검사가 쓴다 */
            final int index;
            /** 오류에 적을 행 번호(RowNumbers) */
            final int rowNo;
            final String key;

            At(SheetData sheet, int index, String key) {
                this.sheet = sheet;
                this.index = index;
                this.rowNo = rowNumbers.of(sheet.file(), index);
                this.key = key;
            }

            void error(String field, String reason) {
                errors.add(new MasterDataError(sheet.file(), sheet.sheet(), rowNo, key, field, reason));
            }
        }

        private interface RowCheck {
            void check(Map<String, Object> row, At at);
        }

        private void forEachRow(String file, RowCheck check) {
            SheetData sheet = data.sheet(file);
            SheetSpec spec = MasterDataSheets.of(file).orElseThrow();
            for (int i = 0; i < sheet.rows().size(); i++) {
                Map<String, Object> row = sheet.rows().get(i);
                check.check(row, new At(sheet, i + 1, spec.keyOf(row)));
            }
        }

        private Map<String, Object> ref(At at, Map<String, Object> row, String field,
                Map<String, Map<String, Object>> target, String targetFile) {
            Object v = row.get(field);
            Map<String, Object> found = v instanceof String s ? target.get(s) : null;
            if (found == null) {
                at.error(field, missing(v, targetFile));
            }
            return found;
        }

        private static String missing(Object value, String targetFile) {
            return value == null ? "값이 없다(" + targetFile + "를 가리켜야 함)" : "없는 값 " + value + " (" + targetFile + "에 없음)";
        }

        private Double number(At at, Map<String, Object> row, String field) {
            Object v = row.get(field);
            if (v instanceof Number n) {
                return n.doubleValue();
            }
            at.error(field, v == null ? "값이 없다(숫자여야 함)" : "숫자가 아니다: " + v);
            return null;
        }

        private static void oneOf(At at, Map<String, Object> row, String field, Set<String> allowed) {
            Object v = row.get(field);
            if (!(v instanceof String s) || !allowed.contains(s)) {
                at.error(field, "허용값이 아니다: " + v + " (허용값 " + allowed + ")");
            }
        }

        private static boolean known(String gap, String value) {
            return KNOWN_GAPS.getOrDefault(gap, Set.of()).contains(value);
        }

        private static String pair(Object a, Object b) {
            String x = String.valueOf(a);
            String y = String.valueOf(b);
            return x.compareTo(y) <= 0 ? x + "|" + y : y + "|" + x;
        }
    }
}
