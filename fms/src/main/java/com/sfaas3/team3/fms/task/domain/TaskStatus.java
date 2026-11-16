package com.sfaas3.team3.fms.task.domain;

import java.util.EnumSet;
import java.util.Set;

/** T3-10 §2 task 상태. PLANNED → ASSIGNED → TO_PICKUP → LOADING → TO_DROPOFF → UNLOADING → COMPLETED. */
public enum TaskStatus {
    PLANNED, ASSIGNED, TO_PICKUP, LOADING, TO_DROPOFF, UNLOADING, COMPLETED, BLOCKED, FAILED, CANCELLED;

    public static final Set<TaskStatus> TERMINAL = EnumSet.of(COMPLETED, FAILED, CANCELLED);
    /** AGV 가 붙어 있는 진행 단계(BLOCKED 는 별도로 AGV 를 계속 점유). */
    public static final Set<TaskStatus> RUNNING = EnumSet.of(ASSIGNED, TO_PICKUP, LOADING, TO_DROPOFF, UNLOADING);

    public boolean isTerminal() {
        return TERMINAL.contains(this);
    }
}
