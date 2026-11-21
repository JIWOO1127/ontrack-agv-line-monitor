package com.sfaas3.team3.report.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sfaas3.team3.report.service.ReportInterpreter.Labels;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 보고서 종류별 AI 해석 지시문 (목적에 맞는 내용으로 쓰게 한다). */
class ReportInterpretationProfileTest {

    private static final String JSON = "{\"report\":\"x\",\"value\":42}";

    @Test
    void 종류_이름이_없거나_ops면_관제_근무_정리_기본값() {
        for (String key : new String[] {null, "", "  ", "ops"}) {
            ReportInterpretationProfile p = ReportInterpretationProfile.of(key);
            assertThat(p.title()).as("key=%s", key).isEqualTo("관제 근무 정리");
            assertThat(p.labels()).isEqualTo(Labels.DEFAULT);
        }
    }

    @Test
    void 종류마다_제목과_응답_제목이_다르다() {
        assertThat(ReportInterpretationProfile.of("bottleneck").title()).isEqualTo("공정 병목");
        assertThat(ReportInterpretationProfile.of("bottleneck").labels())
                .isEqualTo(new Labels("병목 해석", "추가로 확인할 항목"));
        assertThat(ReportInterpretationProfile.of("daily").title()).isEqualTo("일일 실적");
        assertThat(ReportInterpretationProfile.of("daily").labels())
                .isEqualTo(new Labels("실적 평가", "추가로 확인할 항목"));
        assertThat(ReportInterpretationProfile.of("shift").title()).isEqualTo("교대 인수인계");
        assertThat(ReportInterpretationProfile.of("shift").labels())
                .isEqualTo(new Labels("인계 요점", "다음 조가 먼저 확인할 항목"));
        assertThat(ReportInterpretationProfile.of("quality").title()).isEqualTo("공정 품질");
        assertThat(ReportInterpretationProfile.of("quality").labels())
                .isEqualTo(new Labels("품질 해석", "추가로 확인할 항목"));
    }

    @Test
    void 모르는_종류는_거부한다() {
        assertThatThrownBy(() -> ReportInterpretationProfile.of("finance"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("finance");
    }

    @Test
    void 알려진_종류_목록() {
        assertThat(ReportInterpretationProfile.keys())
                .containsExactlyInAnyOrder("ops", "bottleneck", "daily", "shift", "quality");
    }

    @Test
    void 모든_종류의_지시문은_공통_규칙과_요약_JSON과_응답_모양을_담는다() {
        for (String key : ReportInterpretationProfile.keys()) {
            String prompt = ReportInterpretationProfile.of(key).prompt(JSON);
            assertThat(prompt).as(key).contains("원인이나 인과관계를 단정하지 않는다")
                    .contains("JSON에 있는 수치만 인용한다")
                    .contains("한국어로만 쓴다")
                    .contains("status 뜻")
                    .contains("새 값을 만들지 않는다") // 비율에서 대수를 거꾸로 계산하는 식의 새 수치 금지
                    .contains("제목을 붙이지 않는다") // 응답 제목은 서버가 붙인다
                    .contains(JSON)
                    .contains("meaning에는").contains("checks에는"); // 두 항목을 채우라는 말. 모양 자체는 format이 강제한다
        }
    }

    @Test
    void 응답_지침은_모델이_안정적으로_따른_하나의_틀이고_종류별로는_숫자만_다르다() {
        for (String key : ReportInterpretationProfile.keys()) {
            ReportInterpretationProfile p = ReportInterpretationProfile.of(key);
            String prompt = p.prompt(JSON);
            // 11/21 실제 요약으로 qwen3:4b를 8번씩 돌려 베낌이 0번이던 문구. 한 절만 더해도 7/8이 베꼈다 → 바꾸려면 다시 돌려 본다
            assertThat(prompt).as(key)
                    .contains("meaning에는 위 '이 보고서에서 볼 것'을 순서대로 반영해 데이터의 수치로 " + p.sentences()
                            + "문장 이내의 완성된 문장을 쓴다. checks에는 사람이 이어서 확인할 항목을 " + p.minChecks() + "~"
                            + p.maxChecks() + "개, 항목마다 한 문장으로 쓴다.");
            // 응답 모양은 서버가 Ollama 구조화 출력(format)으로 강제한다. 예시 JSON·자리표시자·"베끼지 말라"는 말은
            // 작은 모델을 오히려 그쪽으로 끌어서 그대로 베껴 쓰게 한다(11/21 화면에서 확인)
            assertThat(prompt).as(key).doesNotContain("\"해석 문장\"").doesNotContain("\"확인 항목\"")
                    .doesNotContain("{\"meaning\": ").doesNotContain("베끼지")
                    // 볼 것 목록에 "확인 항목에는 …" 안내를 더하면 실제 요약에서 베낌이 다시 나왔다(11/21, 10번 중 1번)
                    .doesNotContain("확인 항목에는");
            assertThat(p.sentences()).as(key).isBetween(2, 4);
            assertThat(p.minChecks()).as(key).isBetween(2, 3);
            assertThat(p.maxChecks()).as(key).isBetween(p.minChecks(), 5);
        }
    }

    @Test
    void 형식_설명을_그대로_돌려준_응답을_알아본다() {
        for (String key : ReportInterpretationProfile.keys()) {
            ReportInterpretationProfile p = ReportInterpretationProfile.of(key);
            // 지시문의 틀 문구를 베낀 응답, 그리고 11/21 화면에서 실제로 나온 베낌
            assertThat(p.echoesFormatHint(p.labels().meaning() + ":\n" + p.sentences() + "문장 이내의 완성된 문장을 쓴다")).as(key).isTrue();
            assertThat(p.echoesFormatHint("해석입니다.\n\n- 항목마다 한 문장으로 쓴다")).as(key).isTrue();
            assertThat(p.echoesFormatHint("품질 해석:\n품질 해석 3문장 이내\n\n추가로 확인할 항목:\n- 추가로 확인할 항목 2~4개")).as(key).isTrue();
            // 정상 해석(숫자·문장이 있는)은 베낌이 아니다
            assertThat(p.echoesFormatHint(p.labels().meaning() + ":\n실제로 쓴 해석 문장 12대. 2~3개 공정에서 대기가 늘었다."))
                    .as(key).isFalse();
            assertThat(p.echoesFormatHint(null)).as(key).isFalse();
        }
    }

    @Test
    void 지시문에_보고서_제목과_목적이_들어간다() {
        for (String key : ReportInterpretationProfile.keys()) {
            ReportInterpretationProfile p = ReportInterpretationProfile.of(key);
            String prompt = p.prompt(JSON);
            assertThat(prompt).as(key).contains("'" + p.title() + "' 보고서").contains("이 보고서의 목적:");
            assertThat(p.purpose()).as(key).isNotBlank();
        }
    }

    @Test
    void 공정_병목은_대기_비중과_부하율_비교를_보게_하고_표본_기준을_요약에서_가져온다() {
        String prompt = ReportInterpretationProfile.of("bottleneck").prompt(JSON);
        assertThat(prompt).contains("wait_share_pct").contains("peak_queue").contains("load_warn_pct")
                .contains("min_sample").contains("work_min");
    }

    @Test
    void 일일_실적은_계획_대비_달성과_시간대_편차를_보게_한다() {
        String prompt = ReportInterpretationProfile.of("daily").prompt(JSON);
        assertThat(prompt).contains("plan_pct").contains("plan_per_hour").contains("hourly_done")
                .contains("총량").contains("rework");
    }

    @Test
    void 교대_인수인계는_지금_시점_값으로_다음_조가_볼_순서를_정리하게_한다() {
        String prompt = ReportInterpretationProfile.of("shift").prompt(JSON);
        assertThat(prompt).contains("지금 시점").contains("open_alerts").contains("kit_stock_low")
                .contains("agv_battery_below_threshold").contains("다음 근무조").contains("만차");
    }

    @Test
    void 공정_품질은_NG_집중_지점과_표본_기준을_보게_한다() {
        String prompt = ReportInterpretationProfile.of("quality").prompt(JSON);
        assertThat(prompt).contains("first_pass_pct").contains("ng_reason_top").contains("ng_rate_by_step")
                .contains("min_judged");
    }

    @Test
    void 관제_근무_정리는_기존_규칙을_유지한다() {
        String prompt = ReportInterpretationProfile.of("ops").prompt(JSON);
        assertThat(prompt).contains("now_snapshot").contains("vehicle_flow").contains("경보 건수와 작업 건수");
    }

    @Test
    void 다른_종류의_항목_이름은_섞이지_않는다() {
        List<String> ownFields = List.of("wait_share_pct", "plan_pct", "open_alerts", "first_pass_pct", "now_snapshot");
        for (String key : ReportInterpretationProfile.keys()) {
            String prompt = ReportInterpretationProfile.of(key).prompt(JSON);
            long mentioned = ownFields.stream().filter(prompt::contains).count();
            assertThat(mentioned).as("%s 지시문이 다른 종류의 항목 이름을 %d개 포함", key, mentioned).isEqualTo(1);
        }
    }
}
