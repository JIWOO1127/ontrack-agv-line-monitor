package com.sfaas3.team3.report.dto;

import com.sfaas3.team3.report.service.ReportInterpretationService;
import java.time.OffsetDateTime;
import java.util.List;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * AI 해석 응답. text는 모델이 실제로 만든 문장 그대로(검토용 초안).
 *
 * @param model       문장을 만든 로컬 모델 이름
 * @param generatedAt       서버가 응답을 받은 시각(+09:00)
 * @param unverifiedNumbers 문장에 있지만 보낸 요약에 없는 숫자 — 화면이 '확인 필요'로 보인다
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record ReportInterpretationResponse(String model, String text, OffsetDateTime generatedAt,
        List<String> unverifiedNumbers) {

    public static ReportInterpretationResponse from(ReportInterpretationService.Result r) {
        return new ReportInterpretationResponse(r.model(), r.text(), r.generatedAt(), r.unverifiedNumbers());
    }
}
