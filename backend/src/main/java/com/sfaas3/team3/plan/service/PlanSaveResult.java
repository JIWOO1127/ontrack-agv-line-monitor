package com.sfaas3.team3.plan.service;

import com.sfaas3.team3.plan.domain.StoredPlan;

/**
 * 저장 결과.
 *
 * @param duplicate 같은 파일(해시)이 이미 있어 새로 저장하지 않고 기존 계획을 돌려줬다
 */
public record PlanSaveResult(StoredPlan plan, boolean duplicate) {
}
