package com.sfaas3.team3.tracking.domain;

/**
 * 기준정보 라우팅 시트의 공정 한 줄.
 *
 * @param seq         라우팅 순서. 셀 S1~S4는 같은 순서(8)다
 * @param hasStart    START 단계가 있는가 (IN·BF·OUT은 없음, decision D-020)
 * @param hasJudgment END에 OK/NG 판정이 있는가 (셀 S1~S4, 검사 Q1~Q3)
 */
public record StepDef(int seq, String stepId, boolean hasStart, boolean hasJudgment) {
}
