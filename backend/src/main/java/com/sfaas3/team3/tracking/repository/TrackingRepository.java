package com.sfaas3.team3.tracking.repository;

import com.sfaas3.team3.tracking.domain.AgvStatus;
import com.sfaas3.team3.tracking.domain.EquipEventEntry;
import com.sfaas3.team3.tracking.domain.EquipmentEvent;
import com.sfaas3.team3.tracking.domain.EquipmentState;
import com.sfaas3.team3.tracking.domain.FmsTask;
import com.sfaas3.team3.tracking.domain.KitEvent;
import com.sfaas3.team3.tracking.domain.LineState;
import com.sfaas3.team3.tracking.domain.TaskAssignment;
import com.sfaas3.team3.tracking.domain.Vehicle;
import com.sfaas3.team3.tracking.domain.WorkOrderEvent;
import java.time.Instant;
import java.util.List;
import java.util.OptionalLong;
import java.util.concurrent.atomic.AtomicLong;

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

    /** 마지막으로 반영한 fms_task 의 ts(FMS 시계). 없으면 empty. resync-request 의 since 로 쓴다 (T3-73) */
    default java.util.Optional<Instant> lastTaskTs() {
        return java.util.Optional.empty();
    }

    /** 설비 현재 상태. event가 null이 아니면 상태 변화 이력도 쌓는다 */
    void saveEquipment(EquipmentState state, EquipmentEvent event);

    void saveLine(LineState state);

    void saveAgv(AgvStatus status);

    // ---- 상태 묶어 쓰기 (#19, 계획 PR2 D30~D35) ----
    // 바뀐 상태를 주기마다 한 트랜잭션으로 쓴다. 트랜잭션은 부르는 쪽(StateFlusher)이 연다.
    // 기본은 저장하지 않는다(메모리만). 테스트의 가짜 저장소가 고치지 않아도 되게 default 로 둔다.

    /** 설비 현재 상태 여러 행. 한 건 저장(saveEquipment)과 같은 UPSERT. 상태 변화 이력은 saveEquipmentEvents 로 따로 */
    default void saveEquipmentStates(List<EquipmentState> states) {
    }

    /** 설비 상태 변화 이력 여러 행. 같은 (설비, 시각, 바뀐 상태)는 한 번만 쌓인다 */
    default void saveEquipmentEvents(List<EquipmentEvent> events) {
    }

    /** 라인·BF 현재 상태 여러 행 */
    default void saveLineStates(List<LineState> states) {
    }

    /** AGV 현재 상태 여러 행 */
    default void saveAgvStates(List<AgvStatus> states) {
    }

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

    /**
     * 설비 이벤트 메시지 1건 = 1행. 같은 msg_id는 한 번만 저장한다.
     *
     * @return 새로 저장한 행의 id. 같은 msg_id가 이미 있으면 비어 있다(중복: 키트 재고에 다시 반영하지 않는다, T3-64).
     *         저장하지 않는 구현은 받은 순번을 준다(같은 ts의 키트 이벤트는 id가 작은 쪽이 현재값)
     */
    default OptionalLong saveEquipEvent(EquipEventEntry event) {
        return OptionalLong.of(MemoryIds.NEXT.incrementAndGet());
    }

    /**
     * 키트 이벤트(KIT_CONSUMED·KIT_SUPPLIED)를 설비·키트마다 1건: ts가 가장 늦은 것, 같으면 id가 작은 것 (T3-64).
     * 설비별 최근 N건 제한(loadRecentEquipEvents)과 따로 읽어, 다른 이벤트가 쌓여도 키트 재고가 빠지지 않는다.
     */
    default List<KitEvent> loadLatestKitEvents() {
        return List.of();
    }

    /** 저장하지 않는 구현이 행 id 대신 쓰는 받은 순번 */
    final class MemoryIds {
        static final AtomicLong NEXT = new AtomicLong();

        private MemoryIds() {
        }
    }

    /** 설비마다 ts가 늦은 perEquip개. 복구 때 쓴다 */
    default List<EquipEventEntry> loadRecentEquipEvents(int perEquip) {
        return List.of();
    }
}
