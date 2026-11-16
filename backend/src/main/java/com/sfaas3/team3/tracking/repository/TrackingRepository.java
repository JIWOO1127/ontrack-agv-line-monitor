package com.sfaas3.team3.tracking.repository;

import com.sfaas3.team3.tracking.domain.AgvStatus;
import com.sfaas3.team3.tracking.domain.EquipmentEvent;
import com.sfaas3.team3.tracking.domain.EquipmentState;
import com.sfaas3.team3.tracking.domain.LineState;
import com.sfaas3.team3.tracking.domain.Vehicle;
import com.sfaas3.team3.tracking.domain.WorkOrderEvent;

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
}
