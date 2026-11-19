package com.sfaas3.team3.report.service;

import com.sfaas3.team3.common.exception.BusinessException;
import com.sfaas3.team3.common.exception.ErrorCode;

/** AI 해석을 만들지 못함 → 503 AI_UNAVAILABLE. message는 응답에 그대로 나가므로 내부 예외·주소를 넣지 않는다. */
public class ReportInterpreterException extends BusinessException {

    public ReportInterpreterException(String message) {
        super(ErrorCode.AI_UNAVAILABLE, message);
    }
}
