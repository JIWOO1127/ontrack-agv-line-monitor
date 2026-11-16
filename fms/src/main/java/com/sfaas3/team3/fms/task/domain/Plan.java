package com.sfaas3.team3.fms.task.domain;

import java.time.Instant;
import java.util.List;

/** `ontrack/v1/plan/released` 의 계획. 같은 plan_id 를 다시 받으면 덮어쓴다. */
public record Plan(String planId, int version, List<PlanItem> items) {
    public Plan {
        items = List.copyOf(items);
    }

    /** @param plannedStart null 가능(예정 시각 없음) */
    public record PlanItem(int seq, String spec, int qty, Instant plannedStart, int priority) {
        public PlanItem {
            if (qty < 1) {
                throw new IllegalArgumentException("qty >= 1: seq=" + seq);
            }
        }
    }
}
