package com.sfaas3.team3.plan.repository;

import com.sfaas3.team3.plan.domain.PlanLine;
import com.sfaas3.team3.plan.domain.StoredPlan;
import java.util.List;
import java.util.Optional;

/** 투입 계획 표(production_plan, production_plan_item; db/migration/V4__create_production_plan.sql). 트랜잭션은 Service가 연다. */
public interface PlanRepository {

    /** Flyway V4를 반영한 DB에서 두 계획 표를 조회할 수 있는지 확인한다. */
    boolean hasPlanTables();

    /**
     * 계획을 넣는다. 같은 file_hash나 같은 plan_id가 이미 있으면(다른 트랜잭션이 막 넣은 것 포함) 넣지 않고 비어 있다.
     * created_at은 DB 시각(트랜잭션 시작)이고, status는 VALIDATED, version은 1이다.
     *
     * @return 새 행의 id
     */
    Optional<Long> insertPlanIfAbsent(String planId, String fileHash, Long createdBy);

    /** 계획 행을 모두 넣는다. (plan_id, seq)나 (plan_id, row_no)가 겹치면 DataIntegrityViolationException */
    void insertRows(String planId, List<PlanLine> lines);

    /**
     * VALIDATED인 계획만 RELEASED로 바꾼다(조건부 UPDATE). 행 잠금이 걸리므로, 같은 계획을 바꾸려는 다른 트랜잭션은
     * 이 트랜잭션이 끝날 때까지 기다린 뒤 다시 판단한다(커밋됐으면 false, 롤백됐으면 자기가 바꾼다).
     *
     * @return 바꿨으면 true. 없는 계획이거나 이미 RELEASED면 false
     */
    boolean markReleased(String planId, java.time.Instant releasedAt);

    Optional<StoredPlan> findByFileHash(String fileHash);

    Optional<StoredPlan> findByPlanId(String planId);

    /** 계획 행을 seq 오름차순으로. 없는 계획이면 빈 목록 */
    List<PlanLine> findRows(String planId);

    /** 모든 계획. 최근 업로드가 위(created_at 내림차순, 같으면 나중에 넣은 것이 위) */
    List<StoredPlan> findAll();
}
