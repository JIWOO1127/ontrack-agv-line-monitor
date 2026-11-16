package com.sfaas3.team3.plan.service;

import com.sfaas3.team3.common.exception.BusinessException;
import com.sfaas3.team3.common.exception.ErrorCode;
import com.sfaas3.team3.plan.domain.StoredPlan;
import com.sfaas3.team3.plan.dto.PlanReleasedMessage;
import com.sfaas3.team3.plan.dto.PlanResponse;
import com.sfaas3.team3.plan.mqtt.MessagePublisher;
import com.sfaas3.team3.plan.mqtt.PublishException;
import com.sfaas3.team3.plan.repository.PlanRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * 투입 계획 발행 (S01·M10). 한 트랜잭션 안에서:
 * <ol>
 *   <li>VALIDATED → RELEASED 조건부 UPDATE. 행 잠금이 걸려, 동시에 온 다른 발행은 이 트랜잭션이 끝날 때까지 기다린다.</li>
 *   <li>계획·행(seq 순)을 읽어 plan/released 메시지를 만들고, retained·QoS 1로 보내 PUBACK까지 기다린다.</li>
 *   <li>PUBACK을 받으면 커밋. 못 받으면(보내기 전 실패, 시간 초과) 예외 → 롤백되어 VALIDATED로 남는다.</li>
 * </ol>
 * msg_id는 계획마다 고정이라(StoredPlan.releaseMsgId) 재시도해도 받는 쪽이 새 릴리스로 보지 않는다.
 */
public class PlanReleaseService {

    public static final String TOPIC = "ontrack/v1/plan/released";
    static final int QOS = 1;

    private static final Logger log = LoggerFactory.getLogger(PlanReleaseService.class);

    private final PlanRepository repository;
    private final MessagePublisher publisher;
    private final Clock clock;
    private final JsonMapper json = JsonMapper.builder().build();

    public PlanReleaseService(PlanRepository repository, MessagePublisher publisher, Clock clock) {
        this.repository = repository;
        this.publisher = publisher;
        this.clock = clock;
    }

    /**
     * @param releasedBy 발행한 사용자 users.id (감사 로그용). 모르면 null
     * @return 발행된 계획 (status RELEASED)
     * @throws BusinessException            NOT_FOUND: 없는 계획
     * @throws PlanAlreadyReleasedException 이미 발행함
     * @throws PlanPublishFailedException   MQTT 발행이 확인되지 않음. 상태는 VALIDATED
     */
    @Transactional
    public PlanResponse release(String planId, Long releasedBy) {
        Instant now = clock.instant().truncatedTo(ChronoUnit.MILLIS);
        if (!repository.markReleased(planId, now)) {
            if (repository.findByPlanId(planId).isEmpty()) {
                throw new BusinessException(ErrorCode.NOT_FOUND, "계획을 찾을 수 없습니다.");
            }
            throw new PlanAlreadyReleasedException(planId);
        }
        StoredPlan plan = repository.findByPlanId(planId).orElseThrow();
        PlanReleasedMessage message = PlanReleasedMessage.of(plan, repository.findRows(planId), now);
        try {
            publisher.publish(TOPIC, json.writeValueAsBytes(message), QOS, true);
        } catch (PublishException e) {
            log.warn("계획 발행 실패 plan_id={} msg_id={} kind={}: {}", planId, message.msgId(), e.kind(), e.getMessage());
            throw new PlanPublishFailedException(planId, e.kind(), e);
        }
        // 감사 로그 표가 아직 없어 로그로 남긴다 (interface.md §5, plans.md §5)
        log.info("계획 발행 plan_id={} version={} msg_id={} items={} by={}", planId, plan.version(), message.msgId(),
                message.items().size(), releasedBy);
        return PlanResponse.from(plan);
    }
}
