package com.sfaas3.team3.masterdata.service;

/**
 * 올린 파일을 Excel 통합 문서로 읽을 수 없다(빈 파일, xlsx가 아님, 손상, 압축을 풀면 너무 큼).
 * 기준정보 규칙 위반과 달리 내용을 하나도 볼 수 없으므로 공통 400 VALIDATION_ERROR(field "file")가 된다.
 * message는 응답에 그대로 나간다. 파일 내용·내부 예외 내용을 넣지 않는다.
 */
public class MasterDataWorkbookUnreadableException extends RuntimeException {

    public MasterDataWorkbookUnreadableException(String message) {
        super(message);
    }
}
