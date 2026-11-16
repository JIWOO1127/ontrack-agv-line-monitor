package com.sfaas3.team3.tracking.repository;

import com.sfaas3.team3.tracking.domain.FmsTask;
import com.sfaas3.team3.tracking.domain.TaskAssignment;
import java.util.List;

/**
 * 재시작 복구에 쓰는 DB의 task 상태 (T3-26).
 *
 * @param tasks       진행 중인 task 전부 + 보관 시간 안에 끝난 task
 * @param assignments task마다 마지막 배정
 */
public record TaskSnapshot(List<FmsTask> tasks, List<TaskAssignment> assignments) {

    public static TaskSnapshot empty() {
        return new TaskSnapshot(List.of(), List.of());
    }
}
