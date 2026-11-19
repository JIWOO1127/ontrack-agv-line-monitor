package com.sfaas3.team3.fms.reassign.domain;

/**
 * `fms/reassign-request`(interface.md §3.10).
 *
 * @param agvId            옮길 AGV. 비어 있으면 null(→ AGV_NOT_FOUND 로 거절한다)
 * @param expectedRevision 화면이 본 task 의 revision. 없으면 null(검사하지 않는다)
 * @param requestedBy      요청한 사번(감사 로그용, 없을 수 있다). FMS 는 쓰지 않고 보관만 한다
 */
public record ManualReassignRequest(String msgId, String taskId, String agvId, Long expectedRevision,
                                    String requestedBy) {}
