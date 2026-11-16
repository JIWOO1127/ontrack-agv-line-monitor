package com.sfaas3.team3.plan.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sfaas3.team3.plan.service.CsvParser.CsvFormatException;
import com.sfaas3.team3.plan.service.CsvParser.CsvRecord;
import java.util.List;
import org.junit.jupiter.api.Test;

/** RFC 4180 CSV 읽기. 엑셀 "CSV UTF-8" 저장 형식(CRLF, 필요할 때만 따옴표)을 읽을 수 있어야 한다. */
class CsvParserTest {

    @Test
    void 쉼표로_나누고_줄마다_레코드_번호를_붙인다() {
        List<CsvRecord> records = CsvParser.parse("a,b,c\r\n1,2,3\r\n");

        assertThat(records).containsExactly(
                new CsvRecord(1, List.of("a", "b", "c")),
                new CsvRecord(2, List.of("1", "2", "3")));
    }

    @Test
    void 따옴표로_감싼_값_안의_쉼표_따옴표_줄바꿈을_값으로_읽는다() {
        List<CsvRecord> records = CsvParser.parse("id,note\n1,\"A, B \"\"긴급\"\"\n둘째 줄\"\n2,끝\n");

        assertThat(records).containsExactly(
                new CsvRecord(1, List.of("id", "note")),
                new CsvRecord(2, List.of("1", "A, B \"긴급\"\n둘째 줄")),
                new CsvRecord(3, List.of("2", "끝")));
    }

    @Test
    void 빈_칸과_마지막_빈_값을_빈_문자열로_읽는다() {
        assertThat(CsvParser.parse("a,,c,\n")).containsExactly(new CsvRecord(1, List.of("a", "", "c", "")));
        assertThat(CsvParser.parse("\"\",x")).containsExactly(new CsvRecord(1, List.of("", "x")));
    }

    @Test
    void 끝에_줄바꿈이_없어도_마지막_레코드를_읽고_LF와_CRLF를_섞어도_된다() {
        assertThat(CsvParser.parse("a\r\nb\nc")).extracting(CsvRecord::fields)
                .containsExactly(List.of("a"), List.of("b"), List.of("c"));
    }

    @Test
    void 중간의_빈_줄도_레코드_번호를_차지한다() {
        assertThat(CsvParser.parse("a\n\nb\n")).containsExactly(
                new CsvRecord(1, List.of("a")),
                new CsvRecord(2, List.of("")),
                new CsvRecord(3, List.of("b")));
    }

    @Test
    void 닫히지_않은_따옴표는_시작한_레코드_번호와_함께_오류다() {
        assertThatThrownBy(() -> CsvParser.parse("a,b\n1,\"열린 따옴표\n2,3\n"))
                .isInstanceOf(CsvFormatException.class)
                .satisfies(e -> assertThat(((CsvFormatException) e).recordNo()).isEqualTo(2))
                .hasMessageContaining("따옴표");
    }

    @Test
    void 닫는_따옴표_뒤에_글자가_있으면_오류다() {
        assertThatThrownBy(() -> CsvParser.parse("a\n\"값\"뒤\n"))
                .isInstanceOf(CsvFormatException.class)
                .satisfies(e -> assertThat(((CsvFormatException) e).recordNo()).isEqualTo(2));
    }

    @Test
    void 따옴표로_감싸지_않은_값_안의_따옴표는_오류다() {
        assertThatThrownBy(() -> CsvParser.parse("a\n12\"3\n"))
                .isInstanceOf(CsvFormatException.class)
                .satisfies(e -> assertThat(((CsvFormatException) e).recordNo()).isEqualTo(2));
    }
}
