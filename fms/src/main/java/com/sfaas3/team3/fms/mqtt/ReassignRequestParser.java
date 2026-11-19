package com.sfaas3.team3.fms.mqtt;

import com.sfaas3.team3.fms.common.JsonSupport;
import com.sfaas3.team3.fms.reassign.domain.ManualReassignRequest;
import tools.jackson.databind.JsonNode;

/**
 * `ontrack/v1/fms/reassign-request` 파서(interface.md §3.10).
 * `msg_id`·`task_id` 가 없거나 `expected_revision` 이 정수가 아니면 {@link IllegalArgumentException}(답할 수 없는 메시지).
 * `agv_id` 가 비어 있는 것은 오류가 아니라 거절 사유(AGV_NOT_FOUND)다.
 */
public final class ReassignRequestParser {
    private ReassignRequestParser() {}

    public static ManualReassignRequest parse(String json) {
        JsonNode n = JsonSupport.readObject(json);
        Long revision = JsonSupport.has(n, "expected_revision") ? JsonSupport.longValue(n, "expected_revision") : null;
        return new ManualReassignRequest(JsonSupport.text(n, "msg_id"), JsonSupport.text(n, "task_id"),
                JsonSupport.textOrNull(n, "agv_id"), revision, JsonSupport.textOrNull(n, "requested_by"));
    }
}
