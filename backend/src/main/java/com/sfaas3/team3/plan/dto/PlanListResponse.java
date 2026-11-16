package com.sfaas3.team3.plan.dto;

import com.sfaas3.team3.plan.domain.StoredPlan;
import java.util.List;

/**
 * 목록 응답 {"items":[...],"total":n} (interface.md §4).
 *
 * @param total 계획 건수 (= items 개수, 페이지 나누기 없음). 항목의 total(qty 합계)과 다르다
 */
public record PlanListResponse(List<PlanResponse> items, int total) {

    public static PlanListResponse of(List<StoredPlan> plans) {
        List<PlanResponse> items = plans.stream().map(PlanResponse::from).toList();
        return new PlanListResponse(items, items.size());
    }
}
