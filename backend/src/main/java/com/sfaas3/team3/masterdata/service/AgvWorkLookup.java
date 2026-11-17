package com.sfaas3.team3.masterdata.service;

import java.util.List;

/**
 * AGV가 지금 작업 중인지 알려 준다(기준정보 AGV 삭제 보호, master-data-admin.md 4장).
 * 운영 구현은 M8의 현재 상태(TrackingAgvWorkLookup)를 읽는다. 시험에서는 가짜로 바꾼다.
 */
@FunctionalInterface
public interface AgvWorkLookup {

    /** 작업 상태를 모를 때(수집 기능이 꺼짐 등): 아무 AGV도 작업 중이 아니다 */
    AgvWorkLookup NONE = agvId -> AgvWork.IDLE;

    AgvWork find(String agvId);

    /**
     * @param remainingNodes AGV state의 남은 주문 노드 수. 모르면 null
     * @param activeTasks    이 AGV에 배정된 끝나지 않은 FMS task(BLOCKED 포함, COMPLETED·FAILED·CANCELLED 제외)
     */
    record AgvWork(Integer remainingNodes, List<ActiveTask> activeTasks) {

        public static final AgvWork IDLE = new AgvWork(null, List.of());

        public AgvWork {
            activeTasks = List.copyOf(activeTasks);
        }

        /** 남은 노드가 있거나 진행 중인 task가 있으면 작업 중. orderId만으로는 판정하지 않는다(작업이 끝나도 남는다) */
        public boolean busy() {
            return (remainingNodes != null && remainingNodes > 0) || !activeTasks.isEmpty();
        }
    }

    record ActiveTask(String taskId, String status) {
    }
}
