package com.sfaas3.team3.masterdata.domain;

import java.util.List;
import java.util.Optional;

/**
 * 시작할 때 반드시 있어야 하는 기준정보 파일 16개와 행 식별자.
 *
 * <p>파일 목록의 원본은 tools/master-data/xlsx2json.py의 SHEETS 표다(시트가 빠지면 변환기가 멈추고,
 * test_master_data.py가 16개 모두 있고 행이 있는지 검사한다). 새 시트를 더하면 여기에도 더한다.
 * 순서는 적재 순서다(참조되는 시트를 먼저). 키 규칙은 docs/design/master-data-load.md 2장.
 */
public final class MasterDataSheets {

    private MasterDataSheets() {
    }

    public static final List<SheetSpec> ALL = List.of(
            SheetSpec.confirmed("zones.json", "구역", "zone_id"),
            SheetSpec.confirmed("nodes.json", "노드", "node_id"),
            SheetSpec.proposedPair("edges.json", "간선", "from_node", "to_node"),
            SheetSpec.confirmed("stations.json", "스테이션", "station_id"),
            SheetSpec.confirmed("equipment.json", "설비", "equip_id"),
            SheetSpec.proposed("tags.json", "태그", "equip_id", "item"),
            SheetSpec.confirmed("agvs.json", "AGV", "agv_id"),
            SheetSpec.confirmed("specs.json", "사양", "spec_code"),
            SheetSpec.confirmed("routing.json", "라우팅", "seq"),
            SheetSpec.confirmed("kits.json", "키트", "kit_code"),
            SheetSpec.proposed("inventory_policy.json", "재고 기준", "zone_id", "kit_code"),
            SheetSpec.confirmed("codes.json", "공통 코드", "code_group", "code"),
            SheetSpec.proposed("settings.json", "운영 기준", "item"),
            SheetSpec.proposed("production_plan.json", "투입 계획", "plan_id", "seq"),
            SheetSpec.confirmed("routes.json", "운반 구간", "route_id"),
            SheetSpec.proposed("route_matrix.json", "구간 거리표", "from_station", "to_station"));

    public static List<String> fileNames() {
        return ALL.stream().map(SheetSpec::file).toList();
    }

    public static Optional<SheetSpec> of(String file) {
        return ALL.stream().filter(s -> s.file().equals(file)).findFirst();
    }
}
