package com.sfaas3.team3.masterdata.domain;

import java.util.List;
import java.util.Map;

/**
 * 기준정보 16개 시트의 열 계약(원본 JSON의 columns 순서). Excel 내보내기와 Excel 업로드 파서가 같이 쓴다.
 * JSON 객체 순서와 DB jsonb 키 순서에 기대지 않으려고 고정 목록으로 둔다(interface.md §4 내보내기).
 */
public final class MasterDataColumns {

    private static final Map<String, List<String>> COLUMNS = Map.ofEntries(
            Map.entry("zones.json", List.of("zone_id", "zone_name", "zone_type", "line_group", "seq",
                    "cycle_sec", "actor", "stop_cause", "x", "y", "w", "h", "source", "note")),
            Map.entry("nodes.json", List.of("node_id", "x", "y", "kind", "network", "label", "station_id")),
            Map.entry("edges.json", List.of("from_node", "to_node", "network", "length_m", "direction", "traffic_zone")),
            Map.entry("stations.json", List.of("station_id", "station_name", "station_type", "zone_id", "agv_kind",
                    "equip_id", "capacity", "x", "y", "note", "node_id")),
            Map.entry("equipment.json", List.of("equip_id", "equip_name", "equip_type", "zone_id", "qty", "task",
                    "material", "data_source", "signals", "protocol", "endpoint", "das", "basis", "tbd")),
            Map.entry("tags.json", List.of("equip_id", "item", "address", "dtype", "unit", "mode", "period", "access", "tbd")),
            Map.entry("agvs.json", List.of("agv_id", "agv_kind", "job", "home_station", "charge_zone", "battery_low_pct",
                    "battery_full_pct", "speed_empty_mps", "speed_loaded_mps", "max_load_kg", "comm", "note")),
            Map.entry("specs.json", List.of("spec_code", "spec_name", "ratio", "units_per_hour_at_29", "default_cell",
                    "overflow_cell", "step_count", "note")),
            Map.entry("routing.json", List.of("seq", "zone_id", "task_name", "has_start_time", "has_result", "applies_to", "note")),
            Map.entry("kits.json", List.of("kit_code", "kit_name", "spec_code", "cells", "per_vehicle", "supply_route", "tbd")),
            Map.entry("inventory_policy.json", List.of("zone_id", "kit_code", "init_stock", "max_stock", "reorder_point",
                    "supply_qty", "reference")),
            Map.entry("codes.json", List.of("code_group", "code", "code_name", "level_or_rule", "basis")),
            Map.entry("settings.json", List.of("item", "value", "unit", "basis", "tbd")),
            Map.entry("production_plan.json", List.of("plan_id", "seq", "spec", "qty", "planned_start", "priority", "note")),
            Map.entry("routes.json", List.of("route_id", "from_station", "to_station", "purpose", "agv_kind", "length_m",
                    "direction", "note")),
            Map.entry("route_matrix.json", List.of("from_station", "to_station", "network", "length_m",
                    "time_empty_s (1.2 m/s)", "time_loaded_s (1.0 m/s)", "node_path")));

    private MasterDataColumns() {
    }

    /** @throws IllegalStateException 열 계약이 없는 시트 */
    public static List<String> of(SheetSpec spec) {
        List<String> columns = COLUMNS.get(spec.file());
        if (columns == null) {
            throw new IllegalStateException("Excel 열 계약이 없는 기준정보 시트: " + spec.file());
        }
        return columns;
    }
}
