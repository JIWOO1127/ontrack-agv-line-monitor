package com.sfaas3.team3.tracking.service;

import com.sfaas3.team3.common.exception.BusinessException;
import com.sfaas3.team3.common.exception.ErrorCode;
import com.sfaas3.team3.tracking.domain.EquipEventEntry;
import com.sfaas3.team3.tracking.domain.EquipValues;
import com.sfaas3.team3.tracking.domain.FmsTask;
import com.sfaas3.team3.tracking.domain.MasterData;
import com.sfaas3.team3.tracking.domain.StepDef;
import com.sfaas3.team3.tracking.domain.Vehicle;
import com.sfaas3.team3.tracking.dto.AgvResponse;
import com.sfaas3.team3.tracking.dto.EquipmentResponse;
import com.sfaas3.team3.tracking.dto.KitStockResponse;
import com.sfaas3.team3.tracking.dto.TaskResponse;
import com.sfaas3.team3.tracking.dto.VehicleResponse;
import com.sfaas3.team3.tracking.dto.ZoneResponse;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 설비·구역·차량·AGV·FMS task 조회 (docs/api/tracking.md). REST와 WebSocket이 같은 DTO를 쓰도록 여기서 한 번만 바꾼다.
 * 현재 상태 저장소(메모리)를 읽으므로 DB 트랜잭션이 없다. 그래서 @Transactional을 붙이지 않는다.
 *
 * 설비·구역·AGV 목록은 기준정보 전부를 내보내고, 메시지를 아직 못 받은 것은 상태가 null이다(11/16 결정).
 */
public class TrackingQueryService {

    private final TrackingService tracking;

    public TrackingQueryService(TrackingService tracking) {
        this.tracking = tracking;
    }

    /** 매번 지금 기준정보를 본다(기준정보 반영 뒤 목록이 바로 바뀐다, T3-24). 한 응답 안에서는 한 번만 꺼내 쓴다 */
    private MasterData masterData() {
        return tracking.masterData();
    }

    // ---- 설비 ----

    /** 기준정보 설비 전부, 설비 ID 순 */
    public List<EquipmentResponse> equipments() {
        return masterData().equipIds().stream().sorted().map(this::toEquipment).toList();
    }

    public EquipmentResponse equipment(String equipId) {
        if (!masterData().equipIds().contains(equipId)) {
            throw notFound("설비를 찾을 수 없습니다.");
        }
        return toEquipment(equipId);
    }

    private EquipmentResponse toEquipment(String equipId) {
        EquipValues values = tracking.equipValues(equipId).orElse(null); // data는 status와 따로 온다 (T3-47)
        List<EquipEventEntry> equipEvents = tracking.equipEvents(equipId);
        if (!masterData().monitorsEquipment(equipId)) {
            return EquipmentResponse.notMonitored(equipId, tracking.equipmentHistory(equipId), values, equipEvents);
        }
        return tracking.equipment(equipId)
                .map(state -> EquipmentResponse.from(state, tracking.equipmentHistory(equipId),
                        tracking.equipmentDurations(equipId).orElse(null), values, equipEvents))
                .orElseGet(() -> EquipmentResponse.unknown(equipId, values, equipEvents));
    }

    // ---- 구역 ----

    /** 기준정보 구역 전부, 라우팅 순서(IN, M1~M5, BF). 라우팅에 없는 구역은 뒤에 ID 순 */
    public List<ZoneResponse> zones() {
        MasterData md = masterData();
        Set<String> ordered = new LinkedHashSet<>();
        md.steps().stream().map(StepDef::stepId).filter(md.zoneIds()::contains).forEach(ordered::add);
        md.zoneIds().stream().sorted().forEach(ordered::add); // 이미 있으면 Set이 무시한다
        return ordered.stream().map(this::toZone).toList();
    }

    /** 구역 1개. REST에는 없고 /topic/zones 메시지에 쓴다 */
    public ZoneResponse zone(String zoneId) {
        if (!masterData().zoneIds().contains(zoneId)) {
            throw notFound("구역을 찾을 수 없습니다.");
        }
        return toZone(zoneId);
    }

    private ZoneResponse toZone(String zoneId) {
        return tracking.line(zoneId).map(ZoneResponse::from).orElseGet(() -> ZoneResponse.unknown(zoneId));
    }

    // ---- 차량 ----

    /** 받은 차량 전부, 차체 번호 순(번호에 날짜·순번이 들어 있어 등록 순서와 같다) */
    public List<VehicleResponse> vehicles() {
        return tracking.vehicles().stream()
                .sorted(Comparator.comparing(Vehicle::bodyNo))
                .map(VehicleResponse::from)
                .toList();
    }

    public VehicleResponse vehicle(String bodyNo) {
        return tracking.vehicle(bodyNo).map(VehicleResponse::from)
                .orElseThrow(() -> notFound("차량을 찾을 수 없습니다."));
    }

    // ---- AGV ----

    /** 기준정보 AGV 전부, AGV ID 순 */
    public List<AgvResponse> agvs() {
        return masterData().agvIds().stream().sorted().map(this::toAgv).toList();
    }

    public AgvResponse agv(String agvId) {
        if (!masterData().agvIds().contains(agvId)) {
            throw notFound("AGV를 찾을 수 없습니다.");
        }
        return toAgv(agvId);
    }

    private AgvResponse toAgv(String agvId) {
        return tracking.agv(agvId).map(AgvResponse::from).orElseGet(() -> AgvResponse.unknown(agvId));
    }

    // ---- FMS task (T3-26) ----

    /**
     * 메모리에 있는 task, updated_at이 늦은 것부터(같으면 task_id 순).
     *
     * @param status 이 상태만. null이면 거르지 않음. 상태 코드가 아니면 400 VALIDATION_ERROR
     * @param agvId  이 AGV가 맡은 것만. null이면 거르지 않음
     */
    public List<TaskResponse> tasks(String status, String agvId) {
        if (status != null && !MessageValidator.TASK_STATUSES.contains(status)) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "알 수 없는 task 상태입니다.");
        }
        return tracking.tasks().stream()
                .filter(t -> status == null || status.equals(t.status()))
                .filter(t -> agvId == null || agvId.equals(t.agvId()))
                .map(this::toTask)
                .sorted(Comparator.comparing(TaskResponse::updatedAt, Comparator.reverseOrder())
                        .thenComparing(TaskResponse::taskId))
                .toList();
    }

    public TaskResponse task(String taskId) {
        return tracking.task(taskId).map(this::toTask)
                .orElseThrow(() -> notFound("task를 찾을 수 없습니다."));
    }

    private TaskResponse toTask(FmsTask task) {
        return TaskResponse.from(task, tracking.taskAssignment(task.taskId()).orElse(null));
    }

    /** 전역 예외 처리기가 404 NOT_FOUND 오류 형식으로 바꾼다. 메시지에 입력값을 넣지 않는다 */
    // ---- 셀 키트 재고 (T3-64) ----

    /** 지금 기준정보의 재고 기준 조합 전부, 셀·키트 순. 이벤트를 받기 전 조합은 init_stock */
    public List<KitStockResponse> kitStocks() {
        return tracking.kitStocks().stream().map(KitStockResponse::from).toList();
    }

    /** /topic/kit-stocks 본문. 목록 항목과 같은 모양 */
    public KitStockResponse kitStock(String zoneId, String kitCode) {
        return tracking.kitStock(zoneId, kitCode).map(KitStockResponse::from)
                .orElseThrow(() -> notFound("키트 재고를 찾을 수 없습니다."));
    }

    private static BusinessException notFound(String message) {
        return new BusinessException(ErrorCode.NOT_FOUND, message);
    }
}
