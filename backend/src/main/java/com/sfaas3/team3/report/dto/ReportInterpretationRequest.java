package com.sfaas3.team3.report.dto;

import java.util.Map;

/**
 * POST /api/reports/interpretations 본문 (docs/api/report-frontend.md 요청 B).
 *
 * @param summary 화면이 집계한 보고서 요약(수치·이름표·데이터 한계). 차체 번호·사번·원시 기록은 넣지 않는다
 */
public record ReportInterpretationRequest(Map<String, Object> summary) {
}
