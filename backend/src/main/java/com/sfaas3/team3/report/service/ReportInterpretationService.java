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
 * 보고서 종류(summary.report: ops·bottleneck·daily·shift·quality)마다 그 보고서의 목적에 맞는 지시와 응답 제목을 쓴다
 * ({@link ReportInterpretationProfile}). 값이 없으면 관제 근무 정리, 모르는 값이면 400.
 * 실패하면 503(AI_UNAVAILABLE) — 고정 문장으로 대신하지 않는다.
 */
@Service
public class ReportInterpretationService {

    /** 요약 JSON 최대 길이(글자). 원시 기록을 통째로 보내지 못하게 막는다 */
    static final int MAX_SUMMARY_CHARS = 12_000;
    /** 모델 호출 최대 횟수(처음 + 일시적 불량이면 두 번 더). 11/21 화면에서 교대 인수인계는 두 번 시도로도 10번 중 2번이 실패했다 */
    private static final int MAX_ATTEMPTS = 3;
    private static final ZoneId KST = ZoneId.of("Asia/Seoul");
    // 식별자를 모델에 보내지 않는다: 차체 번호(PV5-…), 사번(8자리 숫자)
    private static final Pattern IDENTIFIER = Pattern.compile("PV5-\\d{6}-\\d+|(?<!\\d)\\d{8}(?!\\d)");

    private final ReportInterpreter interpreter;
    private final JsonMapper json = JsonMapper.builder().build();

    public ReportInterpretationService(ReportInterpreter interpreter) {
        this.interpreter = interpreter;
    }

    public Result interpret(Map<String, Object> summary) {
        if (summary == null || summary.isEmpty()) {
            throw new RequestValidationException("summary", "보고서 요약이 비어 있습니다.");
        }
        ReportInterpretationProfile profile = profileOf(summary.get("report"));
        String summaryJson = json.writeValueAsString(summary);
        if (summaryJson.length() > MAX_SUMMARY_CHARS) {
            throw new RequestValidationException("summary",
                    "보고서 요약은 " + MAX_SUMMARY_CHARS + "자 이하여야 합니다.");
        }
        if (IDENTIFIER.matcher(summaryJson).find()) {
            throw new RequestValidationException("summary",
                    "요약에 차체 번호·사번 같은 식별자를 넣지 않습니다.");
        }
        ReportInterpreter.Interpretation out = interpretWithRetry(profile, summaryJson);
        return new Result(out.model(), out.text(), OffsetDateTime.now(KST).truncatedTo(ChronoUnit.MILLIS),
                unverifiedNumbers(out.text(), summaryJson));
    }

    /** 작은 모델이 가끔 내는 일시적 불량(빈 문장·형식 오류·지시문을 베껴 쓴 응답)은 MAX_ATTEMPTS번까지 다시 부른다. 그 밖의 실패는 바로 알린다. */
    private ReportInterpreter.Interpretation interpretWithRetry(ReportInterpretationProfile profile, String summaryJson) {
        ReportInterpreterException last = null;
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            try {
                ReportInterpreter.Interpretation out = interpretOnce(profile, summaryJson);
                if (!profile.echoesFormatHint(out.text())) {
                    return out;
                }
                // 해석 대신 형식 설명이 나왔다. 그대로 내보내면 안내문이 AI 문장처럼 보이므로 쓰지 않는다
                last = new ReportInterpreterException(
                        "AI 해석 서버가 해석 대신 형식 설명을 그대로 돌려주었습니다. 다시 시도해 주세요.", true);
            } catch (ReportInterpreterException e) {
                if (!e.retryable()) {
                    throw e;
                }
                last = e;
            }
        }
        throw last;
    }

    private ReportInterpreter.Interpretation interpretOnce(ReportInterpretationProfile profile, String summaryJson) {
        return interpreter.interpret(profile.prompt(summaryJson), profile.labels());
    }

    /** 요약의 report 값으로 그 보고서의 지시를 고른다. 없으면 관제 근무 정리, 모르는 값이면 모델에 보내지 않고 400 */
    private static ReportInterpretationProfile profileOf(Object report) {
        if (report == null) {
            return ReportInterpretationProfile.OPS;
        }
        if (report instanceof String key) {
            try {
                return ReportInterpretationProfile.of(key);
            } catch (IllegalArgumentException e) {
                // 문자열이 아닌 값과 같은 오류로 알린다
            }
        }
        throw new RequestValidationException("summary.report",
                "알 수 없는 보고서 종류입니다. 쓸 수 있는 값: " + String.join(", ", ReportInterpretationProfile.keys()));
    }

    private static final Pattern NUMBER =Pattern.compile("(?<![\\d.])\\d+(?:\\.\\d+)?");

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
