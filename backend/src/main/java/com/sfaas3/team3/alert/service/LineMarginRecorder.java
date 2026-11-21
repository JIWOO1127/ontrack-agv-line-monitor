package com.sfaas3.team3.alert.service;

import com.sfaas3.team3.alert.domain.AlertLevel;
import com.sfaas3.team3.alert.domain.MarginCalc;
import java.time.Instant;

/**
 * 1초 판정이 여유 계산 값을 넘기는 곳 (T3-100 §3). 구현(LineMarginService)은 5초에 1건만 저장하고, 바로 돌아와야 한다:
 * 1초 판정 스레드에서 불리므로 DB를 기다리면 안 된다.
 */
@FunctionalInterface
public interface LineMarginRecorder {

    /** 이력을 남기지 않는다 (시험, 이력 저장을 쓰지 않는 조립) */
    LineMarginRecorder NONE = (now, calc, level) -> { };

    /**
     * @param calc  이번 계산 값. 계산할 수 없었으면(BF 상태 모름) null
     * @param level 이번 판정 뒤 열린 정지 권고 단계. 없으면 null
     */
    void offer(Instant now, MarginCalc calc, AlertLevel level);
}
