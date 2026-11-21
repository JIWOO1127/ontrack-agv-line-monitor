package com.sfaas3.team3.report.service;

import com.sfaas3.team3.common.exception.BusinessException;
import com.sfaas3.team3.common.exception.ErrorCode;

/**
 * AI 해석을 만들지 못함 → 503 AI_UNAVAILABLE. message는 응답에 그대로 나가므로 내부 예외·주소를 넣지 않는다.
 * retryable이면 모델이 낸 일시적 불량(빈 문장, 형식 오류)이라 한 번 더 부르면 될 수 있다. 연결 실패·시간 초과·설정 문제는
 * 다시 불러도 같아서(시간 초과는 두 번 기다리게 된다) 재시도하지 않는다.
 */
public class ReportInterpreterException extends BusinessException {

    private final boolean retryable;

    public ReportInterpreterException(String message) {
        this(message, false);
    }

    public ReportInterpreterException(String message, boolean retryable) {
        super(ErrorCode.AI_UNAVAILABLE, message);
        this.retryable = retryable;
    }

    public boolean retryable() {
        return retryable;
    }
}
