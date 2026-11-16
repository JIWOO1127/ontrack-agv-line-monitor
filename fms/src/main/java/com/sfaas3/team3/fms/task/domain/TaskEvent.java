package com.sfaas3.team3.fms.task.domain;

import java.time.Instant;

/** task 변경 기록(append-only, 순번 부여). 화면용 `fms/task` 발행의 근거. */
public record TaskEvent(long seq, String taskId, String type, TaskStatus from, TaskStatus to, Instant at,
                        String detail) {}
