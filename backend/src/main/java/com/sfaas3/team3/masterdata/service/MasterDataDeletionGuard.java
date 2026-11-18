package com.sfaas3.team3.masterdata.service;

import com.sfaas3.team3.common.exception.BusinessException;
import com.sfaas3.team3.common.exception.ErrorCode;
import com.sfaas3.team3.masterdata.domain.MasterDataSet;
import com.sfaas3.team3.masterdata.service.AgvWorkLookup.ActiveTask;
import com.sfaas3.team3.masterdata.service.AgvWorkLookup.AgvWork;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 지우면 깨지는 설비·AGV 삭제를 막는다(master-data-admin.md 4장). 행 삭제(DELETE .../rows/{id})와 Excel 반영이 같이 쓴다.
 * 지금 기준정보와 후보를 비교해 후보에서 없어진 설비·AGV ID만 본다(ID를 바꾼 것도 "지우고 새로 추가"라 같이 막힌다).
 * <ul>
 *   <li>설비: 후보의 스테이션 equip_id·태그 equip_id가 그 ID와 정확히 같은 행이 남아 있으면 막는다.
 *       태그의 묶음 표기("S2~S4-EQ1/EQ2" 같은 KNOWN_GAPS)는 실제 ID 참조가 아니라 보지 않는다</li>
 *   <li>AGV: 작업 중(AgvWorkLookup)이면 막는다</li>
 * </ul>
 * 막히면 409 CONFLICT(BusinessException). message에 막힌 ID와 참조·작업을 모두 적는다.
 */
public class MasterDataDeletionGuard {

    static final String EQUIPMENT = "equipment.json";
    static final String STATIONS = "stations.json";
    static final String TAGS = "tags.json";
    static final String AGVS = "agvs.json";

    private final AgvWorkLookup agvWork;

    public MasterDataDeletionGuard(AgvWorkLookup agvWork) {
        this.agvWork = agvWork;
    }

    /**
     * @param current   지금 기준정보. null(버전 0)이면 지울 것이 없다
     * @param candidate 적용하려는 후보
     * @throws BusinessException 409 CONFLICT. 아무것도 바꾸지 않는다
     */
    public void check(MasterDataSet current, MasterDataSet candidate) {
        if (current == null) {
            return;
        }
        List<String> reasons = new ArrayList<>();
        for (String equipId : removedIds(current, candidate, EQUIPMENT, "equip_id")) {
            equipmentReference(equipId, candidate).ifPresent(reasons::add);
        }
        for (String agvId : removedIds(current, candidate, AGVS, "agv_id")) {
            AgvWork work = agvWork.find(agvId);
            if (work.busy()) {
                reasons.add(agvBusy(agvId, work));
            }
        }
        if (!reasons.isEmpty()) {
            throw new BusinessException(ErrorCode.CONFLICT, String.join(" ", reasons));
        }
    }

    private static Optional<String> equipmentReference(String equipId, MasterDataSet candidate) {
        List<String> stations = candidate.has(STATIONS)
                ? candidate.rows(STATIONS).stream()
                        .filter(r -> equipId.equals(r.get("equip_id")))
                        .map(r -> String.valueOf(r.get("station_id")))
                        .toList()
                : List.of();
        long tags = candidate.has(TAGS)
                ? candidate.rows(TAGS).stream().filter(r -> equipId.equals(r.get("equip_id"))).count()
                : 0;
        if (stations.isEmpty() && tags == 0) {
            return Optional.empty();
        }
        return Optional.of("설비 " + equipId + " 삭제 불가: 스테이션 "
                + (stations.isEmpty() ? "없음" : "[" + String.join(", ", stations) + "]")
                + ", 태그 " + tags + "개가 참조합니다. 참조하는 행을 먼저 고치세요.");
    }

    private static String agvBusy(String agvId, AgvWork work) {
        String tasks = work.activeTasks().isEmpty() ? "없음"
                : work.activeTasks().stream().map(MasterDataDeletionGuard::task).collect(Collectors.joining(", "));
        return "AGV " + agvId + " 삭제 불가: 작업 중입니다(남은 노드 "
                + (work.remainingNodes() == null ? "모름" : work.remainingNodes())
                + ", 진행 중 작업 " + tasks + "). 작업이 끝난 뒤 삭제하세요.";
    }

    private static String task(ActiveTask t) {
        return t.taskId() + "(" + t.status() + ")";
    }

    /** current에 있고 candidate에 없는 ID. 시트가 어느 한쪽에 없으면(읽기 실패) 보지 않는다: 검사기가 오류로 알린다 */
    private static Set<String> removedIds(MasterDataSet current, MasterDataSet candidate, String file, String key) {
        if (!current.has(file) || !candidate.has(file)) {
            return Set.of();
        }
        Set<String> removed = ids(current.rows(file), key);
        removed.removeAll(ids(candidate.rows(file), key));
        return removed;
    }

    private static Set<String> ids(List<Map<String, Object>> rows, String key) {
        Set<String> ids = new LinkedHashSet<>();
        for (Map<String, Object> r : rows) {
            if (r.get(key) instanceof String id && !id.isBlank()) {
                ids.add(id);
            }
        }
        return ids;
    }
}
