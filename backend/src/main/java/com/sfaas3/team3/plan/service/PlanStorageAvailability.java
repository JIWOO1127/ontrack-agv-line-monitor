package com.sfaas3.team3.plan.service;

import com.sfaas3.team3.common.exception.BusinessException;
import com.sfaas3.team3.common.exception.ErrorCode;
import com.sfaas3.team3.plan.repository.PlanRepository;
import org.springframework.stereotype.Service;

/** V4를 적용하기 전에는 계획 저장이 필요한 요청을 공통 오류로 처리한다. */
@Service
public class PlanStorageAvailability {

    private final PlanRepository repository;

    public PlanStorageAvailability(PlanRepository repository) {
        this.repository = repository;
    }

    public void requirePlanTables() {
        if (!repository.hasPlanTables()) {
            throw new BusinessException(ErrorCode.NOT_IMPLEMENTED, "투입 계획 저장소가 준비되지 않았습니다.");
        }
    }
}
