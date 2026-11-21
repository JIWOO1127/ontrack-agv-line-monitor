package com.sfaas3.team3.report.service;

import com.sfaas3.team3.report.service.ReportInterpreter.Labels;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 보고서 종류별 AI 해석 지시 (T3-99). 화면이 보내는 요약의 report 값으로 고른다.
 * 종류마다 보고서의 목적이 달라서, 같은 규칙으로 쓰게 하면 모두 "경보·설비" 이야기가 된다.
 * 종류별로 목적, 보게 할 것, 확인 항목의 기준, JSON 키의 한국어 용어, 응답 제목을 따로 정한다.
 * 모델에는 요약 JSON(집계 수치)만 보낸다. 표본 기준 같은 수치는 요약에 담아 보내고(min_sample 등) 여기서는 그 키만 부른다.
 *
 * @param key         요약의 report 값 (ops는 값이 없을 때의 기본)
 * @param title       보고서 이름
 * @param purpose     보고서의 목적 한두 문장
 * @param glossary    JSON 키 → 한국어 용어 풀이
 * @param focus       이 보고서에서 볼 것(번호 붙은 짧은 목록)
 * @param extraRules  이 종류에만 쓰는 규칙
 * @param sentences   해석 문장의 최대 문장 수
 * @param minChecks   확인 항목 최소 개수
 * @param maxChecks   확인 항목 최대 개수
 * @param labels      응답 문장의 두 제목
 */
record ReportInterpretationProfile(String key, String title, String purpose, String glossary, List<String> focus,
        List<String> extraRules, int sentences, int minChecks, int maxChecks, Labels labels) {

    private static final String COMMON_RULES = """
            1. JSON에 있는 수치만 인용한다. 새 수치·사건·설비 이름을 만들지 않는다.
            2. 원인이나 인과관계를 단정하지 않는다. '원인으로 확인되었다'·'때문이다'라고 쓰지 않고 '가능성'·'확인이 필요하다'로만 쓴다.
            3. status가 insufficient·none·error인 영역은 판단하지 말고 데이터가 부족하다고만 쓴다.
            4. limits(데이터 한계)를 고려해, 잘렸을 수 있는 영역은 그렇다고 밝힌다.
            5. JSON 키 이름(영어)을 쓰지 말고 위 용어 풀이의 한국어로 부른다.
            6. 한국어로만 쓴다.
            7. 수치를 더하거나 곱하거나 나눠서 새 값을 만들지 않는다(예: 비율에서 대수를 거꾸로 계산하지 않는다). JSON에 적힌 값 그대로 쓴다.
            8. meaning과 checks의 문장 앞에 '해석:'·'실적 평가:' 같은 제목을 붙이지 않는다(제목은 서버가 붙인다).
            """;

    /** 관제 근무 정리. 요약에 report가 없으면 이것이다(처음 만든 보고서라 기존 요약 모양을 그대로 쓴다). */
    static final ReportInterpretationProfile OPS = new ReportInterpretationProfile(
            "ops", "관제 근무 정리",
            "한 근무(조회 기간) 동안 관제 요원이 본 경보·설비 고장·차량 흐름을 한눈에 정리해, 근무 중 운영 상태를 되짚고 "
                    + "다음 근무에서 확인할 점을 찾는다.",
            "alerts=경보, equipment=설비, vehicle_flow=차량 흐름(생산), now_snapshot=조회 시점 한 번의 값, "
                    + "per_hour=시간당, ack_sec=확인까지 걸린 시간(초), clear_min=해제까지 걸린 시간(분), "
                    + "down_total_min=고장 정지 합계(분), comm_lost_events=통신 끊김 횟수, lead_time_min=리드타임(분), "
                    + "step_dwell_min=공정별 머문 시간(분), rework_total=재작업 횟수",
            List.of("경보 발생 건수·위험 건수와 반복되는 종류, 설비 고장 정지 시간, 차량 완료 대수·리드타임·재작업을 "
                    + "각각의 영역 안에서 설명한다."),
            List.of("now_snapshot에 든 값(현재 미확인 경보, 진행 중 작업)은 조회 시점 한 번의 값이다. 기간 추세로 말하지 않는다.",
                    "서로 다른 영역의 수치를 이어 붙여 새 관계를 만들지 않는다(예: 경보 건수와 작업 건수를 묶어 말하지 않는다)."),
            3, 2, 4,
            Labels.DEFAULT);

    static final ReportInterpretationProfile BOTTLENECK = new ReportInterpretationProfile(
            "bottleneck", "공정 병목",
            "어느 공정 앞에서 차량이 가장 오래 기다렸는지 찾고, 그 대기가 공정 부하율이 높은 곳과 겹치는지 살펴 "
                    + "병목 후보를 좁힌다. 병목의 원인을 진단하는 보고서가 아니다.",
            "vehicles=조회한 차량 수, wait_samples=대기 기록 건수, avg_wait_min=전 공정 평균 대기(분), "
                    + "wait_share_pct=공정에서 보낸 시간 중 대기 비중(%), peak_queue=대기열이 가장 길었던 곳"
                    + "(step 공정 번호, vehicles 기다린 차량 수), steps=공정별 값, step=공정 번호, wait_min=평균 대기(분), "
                    + "work_min=평균 작업(분), n_wait=대기 기록 건수, load_pct=부하율(%), load_warn_pct=부하율 '주의' 기준(%), "
                    + "min_sample=순위를 말할 최소 건수",
            List.of("대기가 가장 긴 공정과 전체 대기 비중(wait_share_pct)을 말한다. 대기 비중이 작으면 눈에 띄는 병목이 없었다고 쓴다.",
                    "peak_queue의 공정과 부하율이 높은 공정이 같은 공정인지 steps 안에서 비교한다. 같은 공정 번호의 "
                            + "대기·작업·부하율끼리만 비교한다.",
                    "load_pct가 load_warn_pct 이상인 공정이 있으면 '주의 기준 이상'이라고만 쓴다."),
            List.of("n_wait가 min_sample 미만인 공정은 평균 대기를 순위로 말하지 않는다(표본 부족).",
                    "대기(wait_min)와 작업(work_min)을 비교해 시간이 대기 쪽에 몰렸는지 작업 쪽에 몰렸는지만 말한다.",
                    "공정 번호(M1·S2 등)는 JSON에 있는 그대로 쓴다. 공정 이름을 새로 지어내지 않는다."),
            3, 2, 4,
            new Labels("병목 해석", "추가로 확인할 항목"));

    static final ReportInterpretationProfile DAILY = new ReportInterpretationProfile(
            "daily", "일일 실적",
            "근무 기간 동안 계획 대비 얼마나 완료했는지 평가하고, 시간대별 편차와 재작업이 목표 달성에 영향을 줬을 가능성을 살핀다.",
            "completed=완료 대수, started=투입 대수, in_progress_now=조회 시점 진행 중 대수, plan_total=계획 총량, "
                    + "plan_pct=계획 대비 완료율(%), per_hour=시간당 완료, plan_per_hour=계획 시간당 대수, "
                    + "lead_time_min=리드타임(분), outlier_count=리드타임 이상치 수, rework=재작업"
                    + "(vehicles 차량 수, total 횟수, pct 비율), hourly_done=시간대별 완료, by_spec=사양별 완료",
            List.of("완료 대수와 계획 총량(plan_total) 대비 달성률(plan_pct)을 말한다.",
                    "per_hour와 plan_per_hour를 비교한다. plan_per_hour는 계획 총량을 시간으로 나눈 단순 계산이지 시간대별 "
                            + "계획 수량이 아니라고 밝힌다.",
                    "hourly_done에서 완료가 많았거나 적었던 시간대를 짚는다.",
                    "재작업(rework)과 리드타임이 실적에 영향을 줬을 가능성을 말한다(단정하지 않는다)."),
            List.of("plan_total이나 plan_pct가 null이면 계획 대비 평가를 하지 않고 계획 정보가 없다고만 쓴다.",
                    "in_progress_now는 조회 시점 한 번의 값이다. 기간 값으로 말하지 않는다.",
                    "시간대별 완료가 달랐던 이유(정지, 경보 등)는 이 JSON에 없으므로 추측하지 않는다."),
            3, 2, 4,
            new Labels("실적 평가", "추가로 확인할 항목"));

    static final ReportInterpretationProfile SHIFT = new ReportInterpretationProfile(
            "shift", "교대 인수인계",
            "근무조가 바뀔 때 다음 근무조가 받아서 바로 확인해야 할 라인의 지금 상태를 요점별로 정리한다. "
                    + "조치를 지시하는 문서가 아니라 인수인계 요점이다.",
            "completed_this_shift=이번 교대 완료 대수(기간 값), vehicles_in_line_now=지금 라인 안 차량 수, "
                    + "line_cells=차량이 있거나 고장인 구역(zone 구역 번호, vehicles 차량 수, state 상태), "
                    + "open_alerts=열린 경보(total 전체, critical 위험, warning 주의, unacked 미확인, kinds 종류·등급·열린 시간(분)), "
                    + "equipment=설비(counts 상태별 대수, down_total_min 이번 교대 고장 정지 합계(분), stopped 지금 정지 대수), "
                    + "agv_battery_below_threshold=배터리 부족 AGV 수, agv_count=전체 AGV 수, "
                    + "kit_stock_low=재주문점 이하 키트(zone 구역, qty 재고, reorder_point 재주문점), "
                    + "transport_tasks_active=진행 중 운송 작업 수",
            List.of("다음 근무조가 위험한 것부터 확인하도록 이 순서로 정리한다: 열린 경보(위험·미확인) → 정지·고장 설비 → "
                    + "배터리 부족 AGV → 키트 재고 부족 → 진행 중 운송 작업과 라인 안 차량·혼잡 구역.",
                    "line_cells의 state에 '만차'나 '대기 많음'이 있는 구역은 먼저 확인할 항목으로 올린다.",
                    "해당 값이 0이거나 비어 있으면 '이상 없음'으로 짧게 인계한다."),
            List.of("completed_this_shift와 down_total_min 외의 값은 모두 지금 시점 값이다. 기간 추세로 말하지 않는다.",
                    "값이 null이면 그 항목은 조회하지 못했다고만 쓰고 이상 없음으로 말하지 않는다.",
                    "정지 여부나 조치를 지시하지 않는다. 확인할 항목으로만 쓴다.",
                    "경보 종류 이름은 JSON에 있는 그대로 쓰고, 어느 설비·차량인지는 JSON에 없으므로 만들지 않는다."),
            4, 2, 5,
            new Labels("인계 요점", "다음 조가 먼저 확인할 항목"));

    static final ReportInterpretationProfile QUALITY = new ReportInterpretationProfile(
            "quality", "공정 품질",
            "어느 공정에서 어떤 사유로 NG가 났는지 찾아 품질 문제가 몰린 지점을 좁힌다. 1차 합격률과 재작업이 생산에 준 부담도 함께 본다.",
            "completed=완료 대수, first_pass_pct=1차 합격률(%, 재작업 없이 완료한 비율), ng_total=NG 건수, "
                    + "judged=판정 건수, rework=재작업(vehicles 차량 수, total 횟수), ng_reason_top=NG 사유 상위"
                    + "(code 사유 코드, count 건수, pct 비율, cum_pct 누적 비율), ng_rate_by_step=공정별 NG율"
                    + "(step 공정, ng NG 건수, judged 판정 수, pct NG율), ng_hourly=시간대별 NG, "
                    + "rework_distribution=재작업 횟수별 차량 수, lead_median_min=리드타임 중앙값(분, without_rework 재작업 없는 차량, "
                    + "with_rework 재작업한 차량), min_judged=NG율을 비교할 최소 판정 수",
            List.of("1차 합격률(first_pass_pct)과 NG 건수·판정 건수를 말한다.",
                    "상위 NG 사유가 누적 몇 %인지로 사유가 한곳에 몰렸는지 말한다(사유는 코드 그대로).",
                    "NG율이 높은 공정(ng_rate_by_step)과 NG가 많았던 시간대를 짚는다."),
            List.of("judged가 min_judged 미만인 공정의 NG율은 판정 수가 적어 흔들리므로 순위로 말하지 않는다.",
                    "NG 사유는 코드로만 부른다. 코드의 뜻이나 물리적 원인을 추측하지 않는다.",
                    "리드타임 비교(lead_median_min)는 재작업이 소요 시간을 늘렸을 가능성만 말한다."),
            3, 2, 4,
            new Labels("품질 해석", "추가로 확인할 항목"));

    private static final Map<String, ReportInterpretationProfile> ALL = new LinkedHashMap<>();

    static {
        for (ReportInterpretationProfile p : List.of(OPS, BOTTLENECK, DAILY, SHIFT, QUALITY)) {
            ALL.put(p.key(), p);
        }
    }

    /**
     * @param key 요약의 report 값. 없거나 비면 관제 근무 정리
     * @throws IllegalArgumentException 모르는 종류
     */
    static ReportInterpretationProfile of(String key) {
        String k = key == null ? "" : key.strip();
        if (k.isEmpty()) {
            return OPS;
        }
        ReportInterpretationProfile p = ALL.get(k);
        if (p == null) {
            throw new IllegalArgumentException("알 수 없는 보고서 종류: " + k);
        }
        return p;
    }

    static Set<String> keys() {
        return ALL.keySet();
    }

    /** 모델에 보낼 지시문 = 목적 + 용어 + 공통 규칙 + 이 종류에서 볼 것·규칙 + 응답 지침 + 요약 JSON */
    String prompt(String summaryJson) {
        StringBuilder sb = new StringBuilder();
        sb.append("너는 자동차 의장 공장 관제 시스템의 '").append(title).append("' 보고서에 붙일 '검토용 해석 초안'을 쓴다.\n");
        sb.append("이 보고서의 목적: ").append(purpose).append('\n');
        sb.append("아래 JSON은 화면이 실제 조회 데이터로 결정론적으로 집계한 값이다. "
                + "status 뜻: ok=집계함, insufficient=표본 부족, none=집계 없음, error=조회 실패.\n");
        sb.append("용어 풀이(JSON 키=뜻): ").append(glossary).append('\n');
        sb.append("공통 규칙:\n").append(COMMON_RULES);
        sb.append("이 보고서에서 볼 것:\n");
        int n = 1;
        for (String f : focus) {
            sb.append(n++).append(". ").append(f).append('\n');
        }
        if (!extraRules.isEmpty()) {
            sb.append("이 보고서의 추가 규칙:\n");
            n = 1;
            for (String r : extraRules) {
                sb.append(n++).append(". ").append(r).append('\n');
            }
        }
        // 응답 모양은 Ollama 구조화 출력(format)이 강제한다. 아래 한 문장은 11/21 실제 요약으로 qwen3:4b를 8번씩 돌려
        // 베낌이 0번이던 문구다. 예시 JSON·자리표시자·"베끼지 말라"는 말을 더하거나 이 문장에 절 하나만 보태도 7/8이 지시문을
        // 그대로 베껴 썼다(화면에서 "품질 해석 3문장 이내"가 AI 문장으로 나옴). 바꾸려면 실제 요약으로 다시 돌려 본다.
        sb.append("meaning에는 위 '이 보고서에서 볼 것'을 순서대로 반영해 데이터의 수치로 ").append(sentences)
                .append("문장 이내의 완성된 문장을 쓴다. checks에는 사람이 이어서 확인할 항목을 ").append(minChecks).append('~')
                .append(maxChecks).append("개, 항목마다 한 문장으로 쓴다.\n");
        sb.append("\n데이터(JSON):\n").append(summaryJson);
        return sb.toString();
    }

    // 지시문의 틀 문구. 모델이 해석 대신 이것을 돌려주는 일이 있다(11/21: "품질 해석 3문장 이내", "추가로 확인할 항목 2~4개")
    private static final List<String> ECHO_HINTS = List.of("문장 이내", "항목마다 한 문장", "볼 것'을 순서대로");
    private static final Pattern ECHO_COUNT = Pattern.compile("항목\\s*\\d~\\d개");

    /**
     * 모델이 해석 대신 지시문의 틀 문구를 그대로 돌려준 응답인지.
     * 작은 모델이 가끔 그렇게 하고, 그대로 보이면 해석이 아니라 안내문이 AI 문장처럼 나온다.
     */
    boolean echoesFormatHint(String text) {
        if (text == null) {
            return false;
        }
        return ECHO_HINTS.stream().anyMatch(text::contains) || ECHO_COUNT.matcher(text).find();
    }
}
