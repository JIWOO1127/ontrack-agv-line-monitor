package com.sfaas3.team3.masterdata.service;

import com.sfaas3.team3.tracking.domain.AgvStatus;
import com.sfaas3.team3.tracking.domain.FmsTask;
import com.sfaas3.team3.tracking.domain.TaskAssignment;
import com.sfaas3.team3.tracking.service.TrackingService;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import org.springframework.beans.factory.ObjectProvider;

/**
 * M8 현재 상태로 AGV 작업 여부를 판정한다.
 * <ul>
 *   <li>AGV state의 remainingNodes &gt; 0 (TrackingService.agv)</li>
 *   <li>이 AGV에 배정된 끝나지 않은 FMS task (TrackingService.tasks, FmsTask.finished). 배정 = task의 agv_id 또는
 *       그 task의 마지막 배정(fms/assignment)의 agv_id. 둘 중 하나라도 이 AGV면 배정으로 본다(재배정 직후에도 놓치지 않게)</li>
 * </ul>
 * orderId는 작업이 끝나도 남을 수 있어 보지 않는다. 수집 기능이 꺼져 TrackingService가 없으면 작업 중인 AGV가 없다고 본다.
 */
public class TrackingAgvWorkLookup implements AgvWorkLookup {

    private final ObjectProvider<TrackingService> tracking;

    public TrackingAgvWorkLookup(ObjectProvider<TrackingService> tracking) {
        this.tracking = tracking;
    }

    @Override
    public AgvWork find(String agvId) {
        TrackingService service = tracking.getIfAvailable();
        if (service == null) {
            return AgvWork.IDLE;
        }
        return evaluate(agvId, service.agv(agvId), service.tasks(), service::taskAssignment);
    }

    static AgvWork evaluate(String agvId, Optional<AgvStatus> agv, List<FmsTask> tasks,
            Function<String, Optional<TaskAssignment>> assignments) {
        Integer remaining = agv.map(AgvStatus::remainingNodes).orElse(null);
        List<ActiveTask> active = tasks.stream()
                .filter(t -> !t.finished())
                .filter(t -> agvId.equals(t.agvId())
                        || assignments.apply(t.taskId()).map(a -> agvId.equals(a.agvId())).orElse(false))
                .sorted(Comparator.comparing(FmsTask::taskId, Comparator.nullsLast(Comparator.naturalOrder())))
                .map(t -> new ActiveTask(t.taskId(), Objects.toString(t.status(), "상태 모름")))
                .toList();
        return new AgvWork(remaining, active);
    }
}
