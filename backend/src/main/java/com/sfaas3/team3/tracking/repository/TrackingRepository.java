package com.sfaas3.team3.tracking.repository;

import com.sfaas3.team3.tracking.domain.AgvStatus;
import com.sfaas3.team3.tracking.domain.EquipEventEntry;
import com.sfaas3.team3.tracking.domain.EquipmentEvent;
import com.sfaas3.team3.tracking.domain.EquipmentState;
import com.sfaas3.team3.tracking.domain.FmsTask;
import com.sfaas3.team3.tracking.domain.LineState;
import com.sfaas3.team3.tracking.domain.TaskAssignment;
import com.sfaas3.team3.tracking.domain.Vehicle;
import com.sfaas3.team3.tracking.domain.WorkOrderEvent;
import java.time.Instant;
import java.util.List;

/**
 * M8 상태 저장소. 같은 값을 두 번 저장해도 결과가 같다 (AGENTS.md §6).
 * 저장은 메시지 1건마다 바로 한다(건별 저장, decision D-012·D-041).
 */
public interface TrackingRepository {

    /** 저장하지 않는 구현. 메모리만 쓰는 단위 테스트용 */
    TrackingRepository NONE = new TrackingRepository() {
        @Override
        public void saveVehicle(Vehicle vehicle, WorkOrderEvent event) {
        }

        @Override
        public void saveEquipment(EquipmentState state, EquipmentEvent event) {
        }

        @Override
        public void saveLine(LineState state) {
        }

        @Override
        public void saveAgv(AgvStatus status) {
        }

        @Override
        public TrackingSnapshot loadAll() {
            return TrackingSnapshot.empty();
        }
    };

    /** 차량 현재 상태(work_order, 이벤트의 공정 work_order_step)와 받은 이벤트(work_order_event) */
    void saveVehicle(Vehicle vehicle, WorkOrderEvent event);

    /** 설비 현재 상태. event가 null이 아니면 상태 변화 이력도 쌓는다 */
    void saveEquipment(EquipmentState state, EquipmentEvent event);

    void saveLine(LineState state);

    void saveAgv(AgvStatus status);

    TrackingSnapshot loadAll();

    // ---- FMS task (T3-26) ----
    // 기본은 저장하지 않는다(메모리만). DB 표(V5)가 반영되면 JdbcTrackingRepository가 구현한다 (decision D-068)

    /**
     * task 현재 상태(1행)와 상태 변화 이력(revision마다 1행).
     *
     * @param msgId      반영한 fms/task 메시지 ID
     * @param prevStatus 반영하기 전 상태. 처음 받은 task면 null
     */
    default void saveTask(FmsTask task, String msgId, String prevStatus) {
    }

    /** 배정 이력(메시지마다 1행). task보다 먼저 와도 저장한다 */
    default void saveAssignment(TaskAssignment assignment) {
    }

    /** 진행 중인 task 전부 + finishedAfter 이후에 끝난 task, task마다 마지막 배정 */
    default TaskSnapshot loadTasks(Instant finishedAfter) {
        return TaskSnapshot.empty();
    }

    // ---- 설비 이벤트 (T3-47) ----
    // 기본은 저장하지 않는다(메모리만). V6 표가 승인·반영되면 JdbcTrackingRepository가 구현한다 (D-068과 같은 방식)

    /** 설비 이벤트 메시지 1건 = 1행. 같은 msg_id는 한 번만 저장한다 */
    default void saveEquipEvent(EquipEventEntry event) {
    }

    /** 설비마다 ts가 늦은 perEquip개. 복구 때 쓴다 */
    default List<EquipEventEntry> loadRecentEquipEvents(int perEquip) {
        return List.of();
    }
}
