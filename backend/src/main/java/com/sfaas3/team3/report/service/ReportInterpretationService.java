package com.sfaas3.team3.report.service;

import com.sfaas3.team3.common.exception.RequestValidationException;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/**
 * 운영 보고서 AI 해석 (T3-74, docs/api/report-frontend.md 요청 B).
 * 화면이 결정론적으로 집계한 요약(summary)만 받아 프롬프트를 만들고, 모델이 실제로 만든 문장을 그대로 돌려준다.
 * 실패하면 503(AI_UNAVAILABLE) — 고정 문장으로 대신하지 않는다.
 */
@Service
public class ReportInterpretationService {

    /** 요약 JSON 최대 길이(글자). 원시 기록을 통째로 보내지 못하게 막는다 */
    static final int MAX_SUMMARY_CHARS = 12_000;
    private static final ZoneId KST = ZoneId.of("Asia/Seoul");
    // 식별자를 모델에 보내지 않는다: 차체 번호(PV5-…), 사번(8자리 숫자)
    private static final Pattern IDENTIFIER = Pattern.compile("PV5-\\d{6}-\\d+|(?<!\\d)\\d{8}(?!\\d)");

    static final String RULES = """
            너는 자동차 의장 공장 관제 시스템의 운영 보고서에 붙일 '검토용 해석 초안'을 쓴다.
            아래 JSON은 화면이 실제 조회 데이터로 결정론적으로 집계한 값이다. status 뜻: ok=집계함, insufficient=표본 부족, none=집계 없음, error=조회 실패.
            규칙:
            1. JSON에 있는 수치만 인용한다. 새 수치·사건·설비 이름을 만들지 않는다.
            2. 원인이나 인과관계를 단정하지 않는다. '원인으로 확인되었다'·'때문이다'라고 쓰지 않고 '가능성'·'확인이 필요하다'로만 쓴다.
            3. status가 insufficient·none·error인 영역은 판단하지 말고 데이터가 부족하다고만 쓴다.
            4. now_snapshot에 든 값(현재 미확인 경보, 진행 중 작업)은 조회 시점 한 번의 값이다. 기간 추세로 말하지 않는다.
            5. limits(데이터 한계)를 고려해, 잘렸을 수 있는 영역은 그렇다고 밝힌다.
            6. 서로 다른 영역의 수치를 이어 붙여 새 관계를 만들지 않는다(예: 경보 건수와 작업 건수를 묶어 말하지 않는다).
            7. JSON 키 이름(영어)을 쓰지 말고 '생산', '운송 작업', '경보', '설비 이벤트'처럼 한국어로 부른다.
            8. 한국어로만 쓴다. JSON으로만 답한다: {"meaning": 운영상 의미 2~3문장, "checks": 다음에 확인할 항목 2~4개(어떤 기록을 서로 대조할지 구체적으로)}
            """;

    private final ReportInterpreter interpreter;
    private final JsonMapper json = JsonMapper.builder().build();

    public ReportInterpretationService(ReportInterpreter interpreter) {
        this.interpreter = interpreter;
    }

    public Result interpret(Map<String, Object> summary) {
        if (summary == null || summary.isEmpty()) {
            throw new RequestValidationException("summary", "보고서 요약이 비어 있습니다.");
        }
        String summaryJson = json.writeValueAsString(summary);
        if (summaryJson.length() > MAX_SUMMARY_CHARS) {
            throw new RequestValidationException("summary",
                    "보고서 요약은 " + MAX_SUMMARY_CHARS + "자 이하여야 합니다.");
        }
        if (IDENTIFIER.matcher(summaryJson).find()) {
            throw new RequestValidationException("summary",
                    "요약에 차체 번호·사번 같은 식별자를 넣지 않습니다.");
        }
        ReportInterpreter.Interpretation out = interpreter.interpret(RULES + "\n데이터(JSON):\n" + summaryJson);
        return new Result(out.model(), out.text(), OffsetDateTime.now(KST).truncatedTo(ChronoUnit.MILLIS),
                unverifiedNumbers(out.text(), summaryJson));
    }

    private static final Pattern NUMBER = Pattern.compile("(?<![\\d.])\\d+(?:\\.\\d+)?");

    /**
     * 모델 문장에 나온 숫자 중 보낸 요약(JSON)에 없는 것 (나온 순서, 중복 없음). 결정론적 검사라 지어낸 수치를 사람이 바로 본다.
     * 4.20과 4.2처럼 값이 같으면 같은 숫자로 본다.
     */
    static List<String> unverifiedNumbers(String text, String summaryJson) {
        Set<BigDecimal> known = new HashSet<>();
        Matcher k = NUMBER.matcher(summaryJson);
        while (k.find()) {
            known.add(new BigDecimal(k.group()).stripTrailingZeros());
        }
        Set<String> out = new LinkedHashSet<>();
        Matcher m = NUMBER.matcher(text == null ? "" : text);
        while (m.find()) {
            if (!known.contains(new BigDecimal(m.group()).stripTrailingZeros())) {
                out.add(m.group());
            }
        }
        return List.copyOf(out);
    }

    /** @param unverifiedNumbers 모델 문장에 있지만 보낸 요약에는 없는 숫자 (사람이 확인해야 함) */
    public record Result(String model, String text, OffsetDateTime generatedAt, List<String> unverifiedNumbers) {
    }
}
