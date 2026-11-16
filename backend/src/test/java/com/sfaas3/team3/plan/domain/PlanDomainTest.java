package com.sfaas3.team3.plan.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import org.junit.jupiter.api.Test;

class PlanDomainTest {

    @Test
    void 파일_해시는_바이트_그대로의_SHA_256_소문자_16진수다() {
        assertThat(FileHash.sha256("abc".getBytes(StandardCharsets.US_ASCII)))
                .isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
    }

    @Test
    void BOM이나_줄_끝이_다르면_다른_파일이다() {
        byte[] lf = "a,b\n".getBytes(StandardCharsets.UTF_8);
        byte[] crlf = "a,b\r\n".getBytes(StandardCharsets.UTF_8);
        byte[] bom = "﻿a,b\n".getBytes(StandardCharsets.UTF_8);

        assertThat(FileHash.sha256(lf)).isNotEqualTo(FileHash.sha256(crlf)).isNotEqualTo(FileHash.sha256(bom));
        assertThat(FileHash.sha256(lf)).isEqualTo(FileHash.sha256("a,b\n".getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void 빈_파일은_해시하지_않는다() {
        assertThatThrownBy(() -> FileHash.sha256(new byte[0])).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> FileHash.sha256(null)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void 우선순위는_CSV_값과_MQTT_숫자를_오간다() {
        assertThat(Priority.fromCsv("보통")).contains(Priority.NORMAL);
        assertThat(Priority.fromCsv("긴급")).contains(Priority.URGENT);
        assertThat(Priority.fromCsv("")).isEmpty();
        assertThat(Priority.fromCsv(null)).isEmpty();
        assertThat(Priority.fromCsv("높음")).isEmpty();
        assertThat(Priority.NORMAL.mqttValue()).isZero();
        assertThat(Priority.URGENT.mqttValue()).isEqualTo(1);
    }

    @Test
    void 최초_업로드_날짜는_UTC가_아니라_KST_날짜다() {
        StoredPlan plan = new StoredPlan(1, "P", 1, PlanStatus.VALIDATED, "0".repeat(64), 1, 1,
                Instant.parse("2026-11-15T15:30:00Z"), null);

        assertThat(plan.uploadDateKst()).isEqualTo(LocalDate.of(2026, 11, 16));
    }

    @Test
    void 검증된_계획은_행_수와_qty_합계를_안다() {
        ValidatedPlan plan = new ValidatedPlan("P", List.of(
                new PlanLine(2, 1, "CARGO", 6, LocalTime.of(9, 0), Priority.NORMAL, null),
                new PlanLine(3, 2, "WAV", 1, null, Priority.URGENT, "")));

        assertThat(plan.rowCount()).isEqualTo(2);
        assertThat(plan.total()).isEqualTo(7);
    }

    @Test
    void 행별_수량은_int_범위여도_합계는_더_클_수_있다() {
        ValidatedPlan plan = new ValidatedPlan("P", List.of(
                new PlanLine(2, 1, "CARGO", Integer.MAX_VALUE, null, Priority.NORMAL, null),
                new PlanLine(3, 2, "CARGO", 1, null, Priority.NORMAL, null)));

        assertThat(plan.total()).isEqualTo((long) Integer.MAX_VALUE + 1);
    }
}
