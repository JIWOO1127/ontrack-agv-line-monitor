package com.sfaas3.team3.alert.repository;

import com.sfaas3.team3.alert.domain.Alert;
import com.sfaas3.team3.alert.domain.AlertEventType;
import com.sfaas3.team3.alert.domain.AlertStatus;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** 경보 저장 (alert, alert_event 표). DB가 원본이다. 테스트는 메모리 가짜로 바꾼다 (AGENTS.md §5) */
public interface AlertRepository {

    /**
     * 경보 1건을 저장한다. id가 없으면 자연키(type, target_kind, target, opened_at)로 넣거나 갱신한다(같은 것을 두 번 넣어도 1행).
     *
     * @param eventType 이력으로 남길 일. null이면 이력 없음(여유 초만 바뀐 경우)
     * @param actor     확인한 사람 사번. 서버 판정이면 null
     * @return id가 붙은 경보
     */
    Alert save(Alert alert, AlertEventType eventType, String actor);

    Optional<Alert> findById(long id);

    /** 열린 것(OPEN·ACKED) 전부. 재시작 복구에 쓴다 */
    List<Alert> findActive();

    /**
     * @param status null이면 열린 것 전부 + 최근 해제 50건, 아니면 그 상태만(해제는 최근 100건). updated_at 최신순
     */
    List<Alert> findRecent(AlertStatus status);

    /** opened_at이 from 이상 to 미만인 정지 위험(LINE_STOP_RISK) 경보. opened_at 순. 원인별 집계에 쓴다 (T3-100) */
    List<Alert> findLineStopRisksOpenedBetween(Instant from, Instant to);
}
