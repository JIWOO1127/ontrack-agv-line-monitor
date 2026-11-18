package com.sfaas3.team3.tracking.controller;

import com.sfaas3.team3.tracking.dto.AgvResponse;
import com.sfaas3.team3.tracking.dto.EquipmentResponse;
import com.sfaas3.team3.tracking.dto.KitStockResponse;
import com.sfaas3.team3.tracking.dto.ListResponse;
import com.sfaas3.team3.tracking.dto.TaskResponse;
import com.sfaas3.team3.tracking.dto.VehicleResponse;
import com.sfaas3.team3.tracking.dto.ZoneResponse;
import com.sfaas3.team3.tracking.service.TrackingQueryService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 설비·구역·차량·AGV·FMS task 조회 (interface.md §4, docs/api/tracking.md). 권한은 로그인(OPERATOR 이상):
 * SecurityConfig의 "그 밖의 API는 로그인" 규칙을 그대로 쓴다. 없는 ID는 Service가 던지고 전역 처리기가 404로 바꾼다.
 *
 * M8이 꺼져 있으면(ontrack.tracking.enabled=false, DB 없이 뜨는 T3-6 테스트) 만들지 않는다 (decision D-045).
 */
@RestController
@RequestMapping("/api")
@ConditionalOnProperty(prefix = "ontrack.tracking", name = "enabled", havingValue = "true", matchIfMissing = true)
public class TrackingQueryController {

    private final TrackingQueryService queryService;

    public TrackingQueryController(TrackingQueryService queryService) {
        this.queryService = queryService;
    }

    @GetMapping("/equipments")
    public ListResponse<EquipmentResponse> equipments() {
        return ListResponse.of(queryService.equipments());
    }

    @GetMapping("/equipments/{equipId}")
    public EquipmentResponse equipment(@PathVariable String equipId) {
        return queryService.equipment(equipId);
    }

    @GetMapping("/zones")
    public ListResponse<ZoneResponse> zones() {
        return ListResponse.of(queryService.zones());
    }

    @GetMapping("/vehicles")
    public ListResponse<VehicleResponse> vehicles() {
        return ListResponse.of(queryService.vehicles());
    }

    @GetMapping("/vehicles/{bodyNo}")
    public VehicleResponse vehicle(@PathVariable String bodyNo) {
        return queryService.vehicle(bodyNo);
    }

    @GetMapping("/agvs")
    public ListResponse<AgvResponse> agvs() {
        return ListResponse.of(queryService.agvs());
    }

    @GetMapping("/agvs/{agvId}")
    public AgvResponse agv(@PathVariable String agvId) {
        return queryService.agv(agvId);
    }

    /** 셀 키트 재고 목록. 재고 기준 조합 전부, 셀·키트 순 (T3-64) */
    @GetMapping("/kit-stocks")
    public ListResponse<KitStockResponse> kitStocks() {
        return ListResponse.of(queryService.kitStocks());
    }

    /** FMS task 목록. ?status=, ?agv_id= 로 거른다 (T3-26) */
    @GetMapping("/tasks")
    public ListResponse<TaskResponse> tasks(@RequestParam(required = false) String status,
                                            @RequestParam(name = "agv_id", required = false) String agvId) {
        return ListResponse.of(queryService.tasks(status, agvId));
    }

    @GetMapping("/tasks/{taskId}")
    public TaskResponse task(@PathVariable String taskId) {
        return queryService.task(taskId);
    }
}
