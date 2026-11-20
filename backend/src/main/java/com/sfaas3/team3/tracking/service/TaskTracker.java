package com.sfaas3.team3.tracking.service;

import com.sfaas3.team3.tracking.domain.FmsTask;
import com.sfaas3.team3.tracking.domain.TaskAssignment;
import com.sfaas3.team3.tracking.dto.FmsAssignmentMessage;
import com.sfaas3.team3.tracking.dto.FmsTaskMessage;
import com.sfaas3.team3.tracking.repository.TaskSnapshot;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * FMS task와 배정의 현재 모습을 관리한다 (계약 3.7·3.8, T3-26).
 *
 * - task는 어느 상태로 처음 와도 새로 만든다. PLANNED가 먼저 온다고 가정하지 않는다 (decision D-066).
 * - 같은 task_id에서 revision이 작거나 같으면 반영하지 않는다. 늦게 온 옛 상태로 되돌아가지 않게.
 * - 배정은 task와 따로 둔다. 배정이 task보다 먼저 와도 잃지 않고, 조회할 때 합친다.
 */
class TaskTracker {

    /** 끝난 task(COMPLETED·CANCELLED·FAILED)를 메모리에 두는 시간. 중복 기억(10분)보다 길게 둔다 (decision D-067) */
    static final Duration FINISHED_RETENTION = Duration.ofMinutes(30);

    // 상태는 저장소에 둔다. 지금은 메모리, 여러 대로 늘리면 Redis (decision D-049)
    private final CurrentStateStore store;

    TaskTracker(CurrentStateStore store) {
        this.store = store;
    }

    /** @return 반영한 task. revision이 작거나 같아 반영하지 않았으면 빈 값 */
    Optional<FmsTask> apply(FmsTaskMessage m, Instant ts, Instant receivedAt) {
        Optional<FmsTask> current = store.getTask(m.taskId());
        if (current.isPresent() && m.revision() <= current.get().revision()) {
            return Optional.empty(); // 이미 같거나 더 새 상태를 갖고 있다
        }
        FmsTask task = new FmsTask(m.taskId(), m.type(), m.status(), m.bodyNo(), m.planId(), m.planSeq(),
                m.spec(), m.leg(), m.fromStation(), m.toStation(), m.kitCode(), m.qty(), m.agvId(), m.etaS(),
                m.blockCause(), m.revision(), ts, receivedAt, m.pickupEtaS());
        store.putTask(task);
        return Optional.of(task);
    }

    /** @return 반영한 배정. 지금 것보다 옛 시각이라 반영하지 않았으면 빈 값 */
    Optional<TaskAssignment> applyAssignment(FmsAssignmentMessage m, Instant ts, Instant receivedAt) {
        Optional<TaskAssignment> current = store.getTaskAssignment(m.taskId());
        if (current.isPresent() && ts.isBefore(current.get().ts())) {
            return Optional.empty(); // 재배정 뒤에 첫 배정이 늦게 왔다
        }
        TaskAssignment assignment = new TaskAssignment(m.msgId(), m.taskId(), m.agvId(), m.prevAgvId(),
                m.reason(), m.detail(), ts, receivedAt);
        store.putTaskAssignment(assignment);
        return Optional.of(assignment);
    }

    /**
     * 보관 시간이 지난 것을 메모리에서 뺀다(DB에는 남는다).
     * 끝난 task(+ 그 배정), task가 끝내 오지 않은 배정. 진행 중인 task는 빼지 않는다.
     *
     * @return 뺀 task 수
     */
    int evict(Instant now) {
        Instant before = now.minus(FINISHED_RETENTION);
        int removed = 0;
        for (FmsTask task : store.allTasks()) {
            if (task.finished() && !task.receivedAt().isAfter(before)) {
                store.removeTask(task.taskId());
                store.removeTaskAssignment(task.taskId());
                removed++;
            }
        }
        for (TaskAssignment a : store.allTaskAssignments()) {
            if (store.getTask(a.taskId()).isEmpty() && !a.receivedAt().isAfter(before)) {
                store.removeTaskAssignment(a.taskId());
            }
        }
        return removed;
    }

    /** 재시작 복구. 받은 시각은 DB 값 그대로 둔다(끝난 task 보관 시간을 이어서 잰다) */
    void restore(TaskSnapshot snapshot) {
        snapshot.tasks().forEach(store::putTask);
        snapshot.assignments().forEach(store::putTaskAssignment);
    }

    Optional<FmsTask> find(String taskId) {
        return store.getTask(taskId);
    }

    Optional<TaskAssignment> assignment(String taskId) {
        return store.getTaskAssignment(taskId);
    }

    List<FmsTask> all() {
        return new ArrayList<>(store.allTasks());
    }
}
