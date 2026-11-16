package com.sfaas3.team3.plan.service;

/**
 * 같은 plan_id의 계획이 다른 파일로 이미 저장돼 있다. 아무것도 저장하지 않았다.
 * 응답 매핑(409 CONFLICT)은 전역 예외 처리기가 한다 (docs/design/plan-store.md 제안).
 */
public class PlanConflictException extends RuntimeException {

    private final String planId;

    public PlanConflictException(String planId) {
        super("이미 같은 plan_id의 다른 파일이 있습니다 (" + planId + "). 새 plan_id로 올려 주세요");
        this.planId = planId;
    }

    public String planId() {
        return planId;
    }
}
