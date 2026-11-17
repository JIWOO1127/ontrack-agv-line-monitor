package com.sfaas3.team3.tracking.repository;

import com.sfaas3.team3.tracking.domain.AgvStatus;
import com.sfaas3.team3.tracking.domain.EquipEventEntry;
import com.sfaas3.team3.tracking.domain.EquipValues;
import com.sfaas3.team3.tracking.domain.EquipmentEvent;
import com.sfaas3.team3.tracking.domain.EquipmentState;
import com.sfaas3.team3.tracking.domain.FmsTask;
import com.sfaas3.team3.tracking.domain.LineState;
import com.sfaas3.team3.tracking.domain.TaskAssignment;
import com.sfaas3.team3.tracking.domain.Vehicle;
import com.sfaas3.team3.tracking.service.CurrentStateStore;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 현재 상태 저장소의 메모리 구현. 서버 한 대일 때 쓴다 (decision D-049).
 * 화면·REST가 다른 스레드에서 읽으므로 ConcurrentHashMap (AGENTS.md §5).
 * 값이 바뀌지 않는 record라, 읽는 쪽이 반쯤 바뀐 값을 보지 않는다.
 */
public class InMemoryCurrentStateStore implements CurrentStateStore {

    private final Map<String, EquipmentState> equipments = new ConcurrentHashMap<>();
    private final Map<String, List<EquipmentEvent>> equipmentHistories = new ConcurrentHashMap<>();
    private final Map<String, List<EquipEventEntry>> equipEvents = new ConcurrentHashMap<>();
    private final Map<String, EquipValues> equipValues = new ConcurrentHashMap<>();
    private final Map<String, LineState> lines = new ConcurrentHashMap<>();
    private final Map<String, Vehicle> vehicles = new ConcurrentHashMap<>();
    private final Map<String, AgvStatus> agvs = new ConcurrentHashMap<>();
    private final Map<String, FmsTask> tasks = new ConcurrentHashMap<>();
    private final Map<String, TaskAssignment> taskAssignments = new ConcurrentHashMap<>();

    @Override
    public Optional<EquipmentState> getEquipment(String equipId) {
        return Optional.ofNullable(equipments.get(equipId));
    }

    @Override
    public void putEquipment(EquipmentState state) {
        equipments.put(state.equipId(), state);
    }

    @Override
    public List<EquipmentState> allEquipments() {
        return List.copyOf(equipments.values());
    }

    @Override
    public List<EquipmentEvent> getEquipmentHistory(String equipId) {
        return equipmentHistories.getOrDefault(equipId, List.of());
    }

    @Override
    public void putEquipmentHistory(String equipId, List<EquipmentEvent> events) {
        equipmentHistories.put(equipId, List.copyOf(events)); // 넘긴 리스트를 나중에 바꿔도 영향 없게
    }

    @Override
    public List<EquipEventEntry> getEquipEvents(String equipId) {
        return equipEvents.getOrDefault(equipId, List.of());
    }

    @Override
    public void putEquipEvents(String equipId, List<EquipEventEntry> events) {
        equipEvents.put(equipId, List.copyOf(events)); // 넘긴 리스트를 나중에 바꿔도 영향 없게
    }

    @Override
    public Optional<EquipValues> getEquipValues(String equipId) {
        return Optional.ofNullable(equipValues.get(equipId));
    }

    @Override
    public void putEquipValues(EquipValues values) {
        equipValues.put(values.equipId(), values);
    }

    @Override
    public Optional<LineState> getLine(String zoneId) {
        return Optional.ofNullable(lines.get(zoneId));
    }

    @Override
    public void putLine(LineState state) {
        lines.put(state.zoneId(), state);
    }

    @Override
    public List<LineState> allLines() {
        return List.copyOf(lines.values());
    }

    @Override
    public Optional<Vehicle> getVehicle(String bodyNo) {
        return Optional.ofNullable(vehicles.get(bodyNo));
    }

    @Override
    public void putVehicle(Vehicle vehicle) {
        vehicles.put(vehicle.bodyNo(), vehicle);
    }

    @Override
    public List<Vehicle> allVehicles() {
        return List.copyOf(vehicles.values());
    }

    @Override
    public Optional<AgvStatus> getAgv(String agvId) {
        return Optional.ofNullable(agvs.get(agvId));
    }

    @Override
    public void putAgv(AgvStatus status) {
        agvs.put(status.agvId(), status);
    }

    @Override
    public List<AgvStatus> allAgvs() {
        return List.copyOf(agvs.values());
    }

    @Override
    public Optional<FmsTask> getTask(String taskId) {
        return Optional.ofNullable(tasks.get(taskId));
    }

    @Override
    public void putTask(FmsTask task) {
        tasks.put(task.taskId(), task);
    }

    @Override
    public void removeTask(String taskId) {
        tasks.remove(taskId);
    }

    @Override
    public List<FmsTask> allTasks() {
        return List.copyOf(tasks.values());
    }

    @Override
    public Optional<TaskAssignment> getTaskAssignment(String taskId) {
        return Optional.ofNullable(taskAssignments.get(taskId));
    }

    @Override
    public void putTaskAssignment(TaskAssignment assignment) {
        taskAssignments.put(assignment.taskId(), assignment);
    }

    @Override
    public void removeTaskAssignment(String taskId) {
        taskAssignments.remove(taskId);
    }

    @Override
    public List<TaskAssignment> allTaskAssignments() {
        return List.copyOf(taskAssignments.values());
    }
}
