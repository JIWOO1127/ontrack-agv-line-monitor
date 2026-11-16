package com.sfaas3.team3.fms.mqtt;

import com.sfaas3.team3.fms.common.JsonSupport;
import com.sfaas3.team3.fms.task.domain.Plan;
import com.sfaas3.team3.fms.task.domain.Plan.PlanItem;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import tools.jackson.databind.JsonNode;

/**
 * `ontrack/v1/plan/released` 파서. 필드는 T3-10 §5 의 예시를 따른다:
 * {@code {msg_id, ts, plan_id, version, items:[{seq, spec, qty, planned_start|null, priority}]}}.
 * 형식이 틀리면 {@link IllegalArgumentException}(호출 측이 "형식 오류"로 센다).
 */
public final class PlanParser {
    private PlanParser() {}

    public static Plan parse(String json) {
        JsonNode root;
        try {
            root = JsonSupport.read(json);
        } catch (Exception e) {
            throw new IllegalArgumentException("plan JSON 이 아님: " + e.getMessage(), e);
        }
        if (root == null || !root.isObject()) {
            throw new IllegalArgumentException("plan 은 객체여야 한다");
        }
        String planId = text(root, "plan_id");
        int version = intOf(root, "version");
        JsonNode items = root.get("items");
        if (items == null || !items.isArray()) {
            throw new IllegalArgumentException("items 배열이 없다");
        }
        List<PlanItem> out = new ArrayList<>();
        Set<Integer> seqs = new HashSet<>();
        for (JsonNode it : items) {
            int seq = intOf(it, "seq");
            if (!seqs.add(seq)) {
                throw new IllegalArgumentException("seq 중복: " + seq);
            }
            JsonNode ps = it.get("planned_start");
            out.add(new PlanItem(seq, text(it, "spec"), intOf(it, "qty"),
                    ps == null || ps.isNull() ? null : OffsetDateTime.parse(ps.asString()).toInstant(),
                    it.has("priority") && !it.get("priority").isNull() ? intOf(it, "priority") : 0));
        }
        return new Plan(planId, version, out);
    }

    private static String text(JsonNode n, String f) {
        JsonNode v = n.get(f);
        if (v == null || !v.isString() || v.asString().isBlank()) {
            throw new IllegalArgumentException(f + " 가 없거나 문자열이 아니다");
        }
        return v.asString();
    }

    private static int intOf(JsonNode n, String f) {
        JsonNode v = n.get(f);
        if (v == null || !v.canConvertToInt() || !v.isIntegralNumber()) {
            throw new IllegalArgumentException(f + " 가 없거나 정수가 아니다");
        }
        return v.asInt();
    }
}
