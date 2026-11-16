package com.sfaas3.team3.plan.service;

import com.sfaas3.team3.plan.dto.PlanListResponse;
import com.sfaas3.team3.plan.repository.PlanRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 계획 목록 GET /api/plans. 진행률(released·done)은 이번 범위에서 계산하지 않는다 (docs/api/plans.md §1). */
@Service
public class PlanQueryService {

    private final PlanRepository repository;

    public PlanQueryService(PlanRepository repository) {
        this.repository = repository;
    }

    @Transactional(readOnly = true)
    public PlanListResponse list() {
        return PlanListResponse.of(repository.findAll());
    }
}
