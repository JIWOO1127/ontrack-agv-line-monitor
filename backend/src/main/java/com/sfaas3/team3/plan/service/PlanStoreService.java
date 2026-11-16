package com.sfaas3.team3.plan.service;

import com.sfaas3.team3.plan.domain.FileHash;
import com.sfaas3.team3.plan.domain.StoredPlan;
import com.sfaas3.team3.plan.domain.ValidatedPlan;
import com.sfaas3.team3.plan.repository.PlanRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 검증을 통과한 계획을 저장한다 (S01·M10). CSV 검증은 하지 않는다(검증기 담당).
 *
 * <ul>
 *   <li>계획과 모든 행을 한 트랜잭션으로 넣는다. 행에서 실패하면 계획도 롤백된다.</li>
 *   <li>같은 파일(원본 바이트 SHA-256)은 계획 한 건만. 다시 오면 기존 계획을 duplicate로 돌려준다(최초 업로드 시각 유지).</li>
 *   <li>같은 plan_id인데 다른 파일이면 PlanConflictException. 기존 계획은 그대로다.</li>
 *   <li>동시에 와도 DB UNIQUE + ON CONFLICT가 한 건만 남긴다. 먼저 조회하지 않고 바로 넣는다.</li>
 * </ul>
 */
@Service
public class PlanStoreService {

    private final PlanRepository repository;

    public PlanStoreService(PlanRepository repository) {
        this.repository = repository;
    }

    /**
     * @param fileBytes  올린 파일 바이트 그대로 (해시용)
     * @param plan       검증기가 만든 계획. 행이 하나 이상 있어야 한다
     * @param uploadedBy 올린 사용자 users.id. 모르면 null
     */
    @Transactional
    public PlanSaveResult save(byte[] fileBytes, ValidatedPlan plan, Long uploadedBy) {
        if (plan == null || plan.planId() == null || plan.lines() == null || plan.lines().isEmpty()) {
            throw new IllegalArgumentException("행이 있는 검증된 계획만 저장한다");
        }
        String hash = FileHash.sha256(fileBytes);

        if (repository.insertPlanIfAbsent(plan.planId(), hash, uploadedBy).isEmpty()) {
            // 넣지 못함 = 같은 파일 또는 같은 plan_id가 이미 커밋돼 있다. 해시를 먼저 본다
            StoredPlan same = repository.findByFileHash(hash).orElse(null);
            if (same != null) {
                return new PlanSaveResult(same, true);
            }
            if (repository.findByPlanId(plan.planId()).isPresent()) {
                throw new PlanConflictException(plan.planId());
            }
            throw new IllegalStateException("계획을 넣지 못했는데 같은 해시·plan_id가 없다: " + plan.planId());
        }
        repository.insertRows(plan.planId(), plan.lines());
        return new PlanSaveResult(repository.findByPlanId(plan.planId()).orElseThrow(), false);
    }
}
