package com.sfaas3.team3.plan.service;

import com.sfaas3.team3.common.exception.ErrorResponse.RowErrorDetail;
import com.sfaas3.team3.plan.domain.ValidatedPlan;
import java.util.List;

/** 성공한 계획 또는 CSV의 검증 오류를 담는다. */
public record PlanCheck(ValidatedPlan plan, List<RowErrorDetail> errors, String message) {
    public PlanCheck {
        errors = List.copyOf(errors);
    }

    public boolean ok() {
        return plan != null;
    }
}
