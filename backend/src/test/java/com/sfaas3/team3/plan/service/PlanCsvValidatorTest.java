package com.sfaas3.team3.plan.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.sfaas3.team3.common.exception.ErrorResponse.RowErrorDetail;
import com.sfaas3.team3.plan.domain.PlanLine;
import com.sfaas3.team3.plan.domain.Priority;
import com.sfaas3.team3.plan.domain.ValidatedPlan;
import java.nio.charset.StandardCharsets;
import java.time.LocalTime;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * 투입 계획 CSV 검사 (interface.md §4, docs/api/plans.md 2장).
 * 사양 목록은 일부러 저장소 JSON(4개)과 다르게 CARGO·CHASSIS 두 개만 준다: 검사가 목록을 하드코딩하지 않고
 * 넘겨받은 활성 사양 시트의 spec_code만 쓰는지 확인한다.
 */
class PlanCsvValidatorTest {

    static final String HEADER = "plan_id,seq,spec,qty,planned_start,priority,note";
    static final Set<String> SPECS = Set.of("CARGO", "CHASSIS");

    final PlanCsvValidator validator = new PlanCsvValidator();

    PlanCheck check(String csv) {
        return validator.validate(csv.getBytes(StandardCharsets.UTF_8), SPECS);
    }

    static String csv(String... dataLines) {
        return HEADER + "\n" + String.join("\n", dataLines) + "\n";
    }

    // ---- 정상 ----

    @Test
    void 정상_CSV는_계획_하나와_행_목록을_돌려준다() {
        PlanCheck result = check(csv(
                "PLAN-261116-01,1,CARGO,6,09:00:00,보통,",
                "PLAN-261116-01,2,CHASSIS,1,,긴급,샤시캡"));

        assertThat(result.ok()).isTrue();
        assertThat(result.errors()).isEmpty();
        ValidatedPlan plan = result.plan();
        assertThat(plan.planId()).isEqualTo("PLAN-261116-01");
        assertThat(plan.rowCount()).isEqualTo(2);
        assertThat(plan.total()).isEqualTo(7);
        assertThat(plan.lines()).containsExactly(
                new PlanLine(2, 1, "CARGO", 6, LocalTime.of(9, 0, 0), Priority.NORMAL, ""),
                new PlanLine(3, 2, "CHASSIS", 1, null, Priority.URGENT, "샤시캡"));
    }

    @Test
    void 따옴표로_감싼_쉼표와_따옴표가_있는_note를_그대로_읽는다() {
        PlanCheck result = check(csv(
                "PLAN-1,1,CHASSIS,1,09:26:00,긴급,\"셀 없이 BF → Q1, \"\"우선\"\" 처리\""));

        assertThat(result.ok()).isTrue();
        assertThat(result.plan().lines().getFirst().note()).isEqualTo("셀 없이 BF → Q1, \"우선\" 처리");
    }

    @Test
    void UTF8_BOM과_CRLF_줄끝_열_순서_바뀜을_허용한다() {
        String text = "﻿seq,plan_id,spec,qty,priority,planned_start,note\r\n1,PLAN-1,CARGO,3,보통,13:00:00,\r\n";

        PlanCheck result = check(text);

        assertThat(result.ok()).isTrue();
        assertThat(result.plan().lines().getFirst())
                .isEqualTo(new PlanLine(2, 1, "CARGO", 3, LocalTime.of(13, 0), Priority.NORMAL, ""));
    }

    @Test
    void 빈_줄은_건너뛰지만_행_번호는_그대로_센다() {
        PlanCheck result = check(csv("PLAN-1,1,CARGO,1,,보통,", "", ",,,,,,", "PLAN-1,2,CARGO,x,,보통,"));

        assertThat(result.errors()).containsExactly(new RowErrorDetail(5, "qty", PlanCsvValidator.NOT_POSITIVE_INT));
    }

    @Test
    void 같은_바이트를_두_번_검사해도_결과가_같다() {
        String text = csv("PLAN-1,1,CARGO,1,,보통,", "PLAN-1,1,WAV,0,,보통,");

        assertThat(check(text)).isEqualTo(check(text));
    }

    // ---- 파일 전체 오류: row null, field "file" ----

    @ParameterizedTest
    @ValueSource(strings = {"", "﻿", "  \r\n\n"})
    void 빈_파일은_row_null_파일_오류다(String text) {
        PlanCheck result = check(text);

        assertThat(result.ok()).isFalse();
        assertThat(result.plan()).isNull();
        assertThat(result.errors()).containsExactly(new RowErrorDetail(null, "file", PlanCsvValidator.EMPTY_FILE));
        assertThat(result.message()).isEqualTo(PlanCsvValidator.FILE_MESSAGE);
    }

    @Test
    void 헤더만_있고_데이터가_없으면_row_null_파일_오류다() {
        assertThat(check(HEADER + "\n\n").errors())
                .containsExactly(new RowErrorDetail(null, "file", PlanCsvValidator.NO_DATA));
    }

    @Test
    void UTF8이_아니면_row_null_파일_오류다() {
        byte[] cp949 = (HEADER + "\nPLAN-1,1,CARGO,1,,").getBytes(java.nio.charset.Charset.forName("MS949"));
        byte[] withKorean = new byte[cp949.length + 2];
        System.arraycopy(cp949, 0, withKorean, 0, cp949.length);
        withKorean[cp949.length] = (byte) 0xBA; // "보"의 CP949 첫 바이트
        withKorean[cp949.length + 1] = (byte) 0xB8;

        PlanCheck result = validator.validate(withKorean, SPECS);

        assertThat(result.errors()).containsExactly(new RowErrorDetail(null, "file", PlanCsvValidator.NOT_UTF8));
    }

    @Test
    void 닫히지_않은_따옴표는_row_null_파일_오류다() {
        PlanCheck result = check(csv("PLAN-1,1,CARGO,1,,보통,\"열린 채로", "PLAN-1,2,CARGO,1,,보통,"));

        assertThat(result.errors()).hasSize(1);
        RowErrorDetail error = result.errors().getFirst();
        assertThat(error.row()).isNull();
        assertThat(error.field()).isEqualTo("file");
        assertThat(error.reason()).contains("2행");
    }

    // ---- 열 이름 오류: row 1 ----

    @Test
    void 빠진_열_양식에_없는_열_두_번_나온_열을_모두_돌려주고_데이터는_검사하지_않는다() {
        PlanCheck result = check("plan_id,seq,seq,spec,planned_start,priority,note,memo\nPLAN-1,1,1,S9,,,,\n");

        assertThat(result.message()).isEqualTo(PlanCsvValidator.HEADER_MESSAGE);
        assertThat(result.errors()).containsExactly(
                new RowErrorDetail(1, "seq", "같은 열이 두 번 있습니다: seq"),
                new RowErrorDetail(1, "memo", "양식에 없는 열입니다: memo"),
                new RowErrorDetail(1, "qty", "없는 열: qty"));
    }

    // ---- 행 오류 ----

    @Test
    void 기준정보_사양_시트에_없는_사양은_행_오류다() {
        // PASSENGER는 저장소 JSON에는 있지만 이 시험의 활성 사양 목록에는 없다
        PlanCheck result = check(csv("PLAN-1,1,PASSENGER,1,,보통,", "PLAN-1,2,cargo,1,,보통,"));

        assertThat(result.message()).isEqualTo("투입 계획에 틀린 행이 2개 있습니다");
        assertThat(result.errors()).containsExactly(
                new RowErrorDetail(2, "spec", "사양 시트에 없는 사양입니다 (PASSENGER)"),
                new RowErrorDetail(3, "spec", "사양 시트에 없는 사양입니다 (cargo)"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "1.5", "abc", "+2", "99999999999"})
    void qty가_1_이상_정수가_아니면_행_오류다(String qty) {
        PlanCheck result = check(csv("PLAN-1,1,CARGO," + qty + ",,보통,"));

        assertThat(result.errors()).containsExactly(new RowErrorDetail(2, "qty", PlanCsvValidator.NOT_POSITIVE_INT));
    }

    @Test
    void seq가_겹치면_뒤에_나온_행이_오류다() {
        PlanCheck result = check(csv("PLAN-1,2,CARGO,1,,보통,", "PLAN-1,1,CARGO,1,,보통,", "PLAN-1,2,CHASSIS,1,,보통,"));

        assertThat(result.errors()).containsExactly(new RowErrorDetail(4, "seq", "순번이 2행과 겹칩니다 (2)"));
    }

    @Test
    void plan_id가_첫_행과_다르면_행_오류다() {
        PlanCheck result = check(csv("PLAN-1,1,CARGO,1,,보통,", "PLAN-2,2,CARGO,1,,보통,"));

        assertThat(result.errors()).containsExactly(
                new RowErrorDetail(3, "plan_id", "한 파일에는 계획 하나만 올립니다. 첫 행의 plan_id(PLAN-1)와 다릅니다"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"09:00", "9:00:00", "24:00:00", "09:60:00", "09:00:60", "2026-11-16T09:00:00+09:00"})
    void planned_start가_HH_mm_ss가_아니면_행_오류다(String value) {
        PlanCheck result = check(csv("PLAN-1,1,CARGO,1," + value + ",보통,"));

        assertThat(result.errors()).containsExactly(new RowErrorDetail(2, "planned_start", PlanCsvValidator.BAD_TIME));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "높음", "0", "NORMAL"})
    void priority가_보통_긴급이_아니면_행_오류다(String value) {
        PlanCheck result = check(csv("PLAN-1,1,CARGO,1,," + value + ","));

        assertThat(result.errors()).containsExactly(new RowErrorDetail(2, "priority", PlanCsvValidator.BAD_PRIORITY));
    }

    @Test
    void 열_개수가_다른_행은_행_오류이고_그_행의_칸은_검사하지_않는다() {
        PlanCheck result = check(csv("PLAN-1,1,CARGO,1,,보통,메모,남는 칸", "PLAN-1,2,CARGO,1,,보통"));

        assertThat(result.errors()).containsExactly(
                new RowErrorDetail(2, "file", "열 개수가 7개가 아닙니다 (8개)"),
                new RowErrorDetail(3, "file", "열 개수가 7개가 아닙니다 (6개)"));
    }

    @Test
    void 여러_행과_여러_필드의_오류를_한_번에_모두_돌려준다() {
        PlanCheck result = check(csv(
                "PLAN-1,1,CARGO,6,09:00:00,보통,정상",
                ",x,S9,0,9시,높음,",
                "PLAN-1,1,CHASSIS,-3,,긴급,\"쉼표, 있는 메모\"",
                "PLAN-1,3,WAV,2,25:00:00,,"));

        assertThat(result.ok()).isFalse();
        assertThat(result.plan()).isNull();
        assertThat(result.message()).isEqualTo("투입 계획에 틀린 행이 3개 있습니다");
        assertThat(result.errors()).containsExactly(
                new RowErrorDetail(3, "plan_id", PlanCsvValidator.REQUIRED),
                new RowErrorDetail(3, "seq", PlanCsvValidator.NOT_POSITIVE_INT),
                new RowErrorDetail(3, "spec", "사양 시트에 없는 사양입니다 (S9)"),
                new RowErrorDetail(3, "qty", PlanCsvValidator.NOT_POSITIVE_INT),
                new RowErrorDetail(3, "planned_start", PlanCsvValidator.BAD_TIME),
                new RowErrorDetail(3, "priority", PlanCsvValidator.BAD_PRIORITY),
                new RowErrorDetail(4, "seq", "순번이 2행과 겹칩니다 (1)"),
                new RowErrorDetail(4, "qty", PlanCsvValidator.NOT_POSITIVE_INT),
                new RowErrorDetail(5, "spec", "사양 시트에 없는 사양입니다 (WAV)"),
                new RowErrorDetail(5, "planned_start", PlanCsvValidator.BAD_TIME),
                new RowErrorDetail(5, "priority", PlanCsvValidator.BAD_PRIORITY));
    }

    @Test
    void 필수값이_빈_행은_필드마다_오류다() {
        PlanCheck result = check(csv(" ,,,,,보통,"));

        assertThat(result.errors()).containsExactly(
                new RowErrorDetail(2, "plan_id", PlanCsvValidator.REQUIRED),
                new RowErrorDetail(2, "seq", PlanCsvValidator.REQUIRED),
                new RowErrorDetail(2, "spec", PlanCsvValidator.REQUIRED),
                new RowErrorDetail(2, "qty", PlanCsvValidator.REQUIRED));
    }

    @Test
    void plan_id는_영문_숫자_하이픈_밑줄_40자_이하다() {
        PlanCheck result = check(csv("PLAN 1/x,1,CARGO,1,,보통,"));

        assertThat(result.errors()).containsExactly(new RowErrorDetail(2, "plan_id", PlanCsvValidator.BAD_PLAN_ID));
        assertThat(check(csv("A".repeat(40) + ",1,CARGO,1,,보통,")).ok()).isTrue();
        assertThat(check(csv("A".repeat(41) + ",1,CARGO,1,,보통,")).errors())
                .containsExactly(new RowErrorDetail(2, "plan_id", PlanCsvValidator.BAD_PLAN_ID));
    }

    @Test
    void 활성_사양_시트가_비어_있으면_모든_사양이_행_오류다() {
        PlanCheck result = validator.validate(csv("PLAN-1,1,CARGO,1,,보통,").getBytes(StandardCharsets.UTF_8), Set.of());

        assertThat(result.errors()).extracting(RowErrorDetail::field).containsExactly("spec");
    }

    @Test
    void 행_목록은_수정할_수_없다() {
        List<PlanLine> lines = check(csv("PLAN-1,1,CARGO,1,,보통,")).plan().lines();

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> lines.add(null))
                .isInstanceOf(UnsupportedOperationException.class);
    }
}
