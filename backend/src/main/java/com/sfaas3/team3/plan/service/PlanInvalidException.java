package com.sfaas3.team3.plan.service;

import com.sfaas3.team3.common.exception.ErrorCode;
import com.sfaas3.team3.common.exception.ErrorResponse.RowErrorDetail;
import java.util.List;
import java.util.Objects;

public class PlanInvalidException extends RuntimeException {

    private final List<RowErrorDetail> errors;

    public PlanInvalidException(List<RowErrorDetail> errors) {
        super(summary(errors));
        this.errors = List.copyOf(errors);
    }

    public List<RowErrorDetail> errors() {
        return errors;
    }

    private static String summary(List<RowErrorDetail> errors) {
        long invalidRows = errors.stream().map(RowErrorDetail::row).filter(Objects::nonNull).distinct().count();
        if (invalidRows == 0) {
            return ErrorCode.PLAN_INVALID.defaultMessage();
        }
        return "투입 계획에 틀린 행이 " + invalidRows + "개 있습니다";
    }
}
