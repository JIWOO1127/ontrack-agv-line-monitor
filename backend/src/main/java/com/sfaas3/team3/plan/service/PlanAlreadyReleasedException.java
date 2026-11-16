package com.sfaas3.team3.plan.service;

/**
 * 이미 발행한 계획을 다시 발행하려 했다. 응답은 409 CONFLICT (interface.md §6).
 * ErrorCode.CONFLICT(M9 PR #24)가 이 브랜치에 들어오면 전역 예외 처리기에서 매핑한다.
 */
public class PlanAlreadyReleasedException extends RuntimeException {

    private final String planId;

    public PlanAlreadyReleasedException(String planId) {
        super("이미 발행된 계획입니다. (" + planId + ")");
        this.planId = planId;
    }

    public String planId() {
        return planId;
    }
}
