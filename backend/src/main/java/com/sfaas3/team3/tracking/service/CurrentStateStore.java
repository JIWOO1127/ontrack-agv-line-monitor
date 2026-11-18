package com.sfaas3.team3.tracking.service;

import com.sfaas3.team3.tracking.domain.AgvStatus;
import com.sfaas3.team3.tracking.domain.EquipEventEntry;
import com.sfaas3.team3.tracking.domain.EquipValues;
import com.sfaas3.team3.tracking.domain.EquipmentEvent;
import com.sfaas3.team3.tracking.domain.EquipmentState;
import com.sfaas3.team3.tracking.domain.FmsTask;
import com.sfaas3.team3.tracking.domain.LineState;
import com.sfaas3.team3.tracking.domain.TaskAssignment;
import com.sfaas3.team3.tracking.domain.Vehicle;
import java.util.List;
import java.util.Optional;

/**
 * M8의 현재 상태 저장소: 설비·라인·차량·AGV·FMS task의 최신값과 설비별 최근 이력.
 * 지금 구현은 서버 메모리(InMemoryCurrentStateStore). OnTrack을 여러 대 띄우면 Redis 구현으로 바꾼다 (decision D-049).
 * 원본은 DB(TrackingRepository)이고, 이 저장소는 빠르게 읽기 위한 사본이다.
 *
 * - 값은 바뀌지 않는 record다. 그대로 JSON으로 바꿀 수 있어 Redis Hash/JSON에 넣을 수 있다.
 * - 마지막 수신 시각(lastReceivedAt)은 각 record 안에 함께 저장한다. 통신 끊김 판정은 여기서 읽는다.
 *   Redis로 바꿀 때 TTL로 대신할 수 있다.
 * - 메서드는 단건 get/put과 전체 목록뿐이다. 판단(통신 끊김, 회차 등)은 tracker가 한다.
 */
public interface CurrentStateStore {

    Optional<EquipmentState> getEquipment(String equipId);

    void putEquipment(EquipmentState state);

    List<EquipmentState> allEquipments();

    /** 설비 상태 변화 이력. 오래된 것부터. 없으면 빈 목록 */
    List<EquipmentEvent> getEquipmentHistory(String equipId);

    void putEquipmentHistory(String equipId, List<EquipmentEvent> events);

    // ---- 설비가 보낸 이벤트·값 (T3-47). 상태 변화 이력과 따로 둔다 ----

    /** 설비 이벤트(equip/{id}/event). ts 순서로 오래된 것부터. 없으면 빈 목록 */
    List<EquipEventEntry> getEquipEvents(String equipId);

    void putEquipEvents(String equipId, List<EquipEventEntry> events);

    /** 설비의 마지막 값(equip/{id}/data) */
    Optional<EquipValues> getEquipValues(String equipId);

    void putEquipValues(EquipValues values);

    Optional<LineState> getLine(String zoneId);

    void putLine(LineState state);

    List<LineState> allLines();

    Optional<Vehicle> getVehicle(String bodyNo);

    void putVehicle(Vehicle vehicle);

    List<Vehicle> allVehicles();

    Optional<AgvStatus> getAgv(String agvId);

    void putAgv(AgvStatus status);

    List<AgvStatus> allAgvs();

    // ---- FMS task (T3-26). 배정은 task와 따로 둔다: 배정이 task보다 먼저 올 수 있다 ----

    Optional<FmsTask> getTask(String taskId);

    void putTask(FmsTask task);

    void removeTask(String taskId);

    List<FmsTask> allTasks();

    Optional<TaskAssignment> getTaskAssignment(String taskId);

    void putTaskAssignment(TaskAssignment assignment);

    void removeTaskAssignment(String taskId);

    List<TaskAssignment> allTaskAssignments();
}
