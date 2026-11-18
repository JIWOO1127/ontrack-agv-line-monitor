package com.sfaas3.team3.masterdata.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.sfaas3.team3.masterdata.service.AgvWorkLookup.ActiveTask;
import com.sfaas3.team3.masterdata.service.AgvWorkLookup.AgvWork;
import com.sfaas3.team3.tracking.domain.AgvStatus;
import com.sfaas3.team3.tracking.domain.FmsTask;
import com.sfaas3.team3.tracking.domain.TaskAssignment;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

/** AGV 작업 중 판정: remainingNodes &gt; 0 또는 이 AGV에 배정된 끝나지 않은 FMS task. orderId만으로는 판정하지 않는다 */
class TrackingAgvWorkLookupTest {

    static final Instant T = Instant.parse("2026-11-17T01:00:00Z");
    static final String AGV = "AGV-B01";

    static AgvStatus agv(Integer remainingNodes, String orderId) {
        return new AgvStatus(AGV, 1.0, 2.0, 0.0, "N1", false, 80.0, orderId, List.of(), List.of(),
                remainingNodes, remainingNodes, false, 1, T, T);
    }

    static FmsTask task(String taskId, String status, String agvId) {
        return new FmsTask(taskId, "BODY", status, "B001", "P1", 1, "SPEC", 1, "ST-A", "ST-B", agvId, 30, null,
                1, T, T);
    }

    static AgvWork evaluate(Optional<AgvStatus> agv, List<FmsTask> tasks) {
        return TrackingAgvWorkLookup.evaluate(AGV, agv, tasks, id -> Optional.empty());
    }

    @Test
    void remainingNodes만_양수여도_작업_중이다() {
        AgvWork work = evaluate(Optional.of(agv(3, "ORD-1")), List.of());

        assertThat(work.busy()).isTrue();
        assertThat(work.remainingNodes()).isEqualTo(3);
        assertThat(work.activeTasks()).isEmpty();
    }

    @Test
    void 진행_중인_task만_있어도_작업_중이다() {
        AgvWork work = evaluate(Optional.of(agv(0, null)), List.of(task("T-1", "IN_PROGRESS", AGV)));

        assertThat(work.busy()).isTrue();
        assertThat(work.activeTasks()).containsExactly(new ActiveTask("T-1", "IN_PROGRESS"));
    }

    @Test
    void 배정된_BLOCKED_task도_작업_중이다() {
        AgvWork work = evaluate(Optional.empty(), List.of(task("T-2", "BLOCKED", AGV)));

        assertThat(work.busy()).isTrue();
        assertThat(work.activeTasks()).containsExactly(new ActiveTask("T-2", "BLOCKED"));
    }

    @Test
    void 종료_이력만_있으면_작업_중이_아니다() {
        AgvWork work = evaluate(Optional.of(agv(0, "T-OLD")), List.of(
                task("T-3", "COMPLETED", AGV), task("T-4", "FAILED", AGV), task("T-5", "CANCELLED", AGV)));

        assertThat(work.busy()).isFalse();
        assertThat(work.activeTasks()).isEmpty();
    }

    @Test
    void orderId가_남아_있어도_남은_노드와_진행_중_task가_없으면_작업_중이_아니다() {
        assertThat(evaluate(Optional.of(agv(0, "ORD-DONE")), List.of()).busy()).isFalse();
        assertThat(evaluate(Optional.of(agv(null, "ORD-DONE")), List.of()).busy()).isFalse();
    }

    @Test
    void 다른_AGV의_진행_중_task는_보지_않는다() {
        assertThat(evaluate(Optional.empty(), List.of(task("T-6", "IN_PROGRESS", "AGV-B02"))).busy()).isFalse();
    }

    @Test
    void task의_agv_id가_비어도_마지막_배정이_이_AGV면_작업_중이다() {
        TaskAssignment assigned = new TaskAssignment("m1", "T-7", AGV, null, "ASSIGN", null, T, T);
        Map<String, TaskAssignment> assignments = Map.of("T-7", assigned);

        AgvWork work = TrackingAgvWorkLookup.evaluate(AGV, Optional.empty(), List.of(task("T-7", "ASSIGNED", null)),
                id -> Optional.ofNullable(assignments.get(id)));

        assertThat(work.activeTasks()).containsExactly(new ActiveTask("T-7", "ASSIGNED"));
    }

    @Test
    void 수집_기능이_꺼져_TrackingService가_없으면_작업_중인_AGV가_없다() {
        TrackingAgvWorkLookup lookup = new TrackingAgvWorkLookup(
                new StaticListableBeanFactory().getBeanProvider(com.sfaas3.team3.tracking.service.TrackingService.class));

        assertThat(lookup.find(AGV).busy()).isFalse();
    }
}
