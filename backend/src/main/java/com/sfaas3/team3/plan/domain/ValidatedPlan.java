package com.sfaas3.team3.plan.domain;

import java.util.List;

/**
 * CSV 검증을 통과한 계획 (한 파일 = plan_id 하나). 검증기가 만들고 저장 서비스가 받는다.
 * 파일 해시는 여기 넣지 않는다. 저장 서비스가 원본 바이트에서 직접 계산한다(FileHash).
 */
public record ValidatedPlan(String planId, List<PlanLine> lines) {

    public ValidatedPlan {
        lines = lines == null ? null : List.copyOf(lines);
    }

    /** 데이터 행 수 */
    public int rowCount() {
        return lines.size();
    }

    /** qty 합계 (계획 대수) */
    public long total() {
        return lines.stream().mapToLong(PlanLine::qty).sum();
    }
}
