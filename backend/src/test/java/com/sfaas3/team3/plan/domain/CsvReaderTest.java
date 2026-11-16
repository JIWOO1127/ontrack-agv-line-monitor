package com.sfaas3.team3.plan.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;

/** RFC 4180 CSV 읽기. 행 번호는 CSV 레코드 순번(1부터)이다. */
class CsvReaderTest {

    @Test
    void 쉼표로_나누고_레코드_순번을_붙인다() {
        List<CsvRecord> records = CsvReader.read("a,b,c\n1,2,3\n");

        assertThat(records).containsExactly(
                new CsvRecord(1, List.of("a", "b", "c")),
                new CsvRecord(2, List.of("1", "2", "3")));
    }

    @Test
    void 따옴표로_감싼_값_안의_쉼표와_두_번_쓴_따옴표를_값으로_읽는다() {
        List<CsvRecord> records = CsvReader.read("note,x\r\n\"BF → Q1, 셀 없음\",\"그는 \"\"긴급\"\"이라 했다\"\r\n");

        assertThat(records.get(1).fields()).containsExactly("BF → Q1, 셀 없음", "그는 \"긴급\"이라 했다");
    }

    @Test
    void 따옴표_안의_줄바꿈은_한_레코드로_센다() {
        List<CsvRecord> records = CsvReader.read("a,b\n\"첫 줄\n둘째 줄\",2\n3,4");

        assertThat(records).hasSize(3);
        assertThat(records.get(1)).isEqualTo(new CsvRecord(2, List.of("첫 줄\n둘째 줄", "2")));
        assertThat(records.get(2)).isEqualTo(new CsvRecord(3, List.of("3", "4")));
    }

    @Test
    void 빈_칸과_끝의_빈_값을_그대로_둔다() {
        assertThat(CsvReader.read("a,,c,\n").getFirst().fields()).containsExactly("a", "", "c", "");
    }

    @Test
    void 빈_줄도_레코드로_센다() {
        List<CsvRecord> records = CsvReader.read("a\n\nb\n");

        assertThat(records).extracting(CsvRecord::number).containsExactly(1, 2, 3);
        assertThat(records.get(1).fields()).containsExactly("");
    }

    @Test
    void 빈_문자열은_레코드가_없다() {
        assertThat(CsvReader.read("")).isEmpty();
    }

    @Test
    void 닫히지_않은_따옴표는_시작한_레코드_번호와_함께_실패한다() {
        assertThatThrownBy(() -> CsvReader.read("a,b\n1,\"열린 채로\n2,3\n"))
                .isInstanceOf(CsvSyntaxException.class)
                .satisfies(e -> assertThat(((CsvSyntaxException) e).recordNumber()).isEqualTo(2));
    }

    @Test
    void 닫는_따옴표_뒤에_다른_글자가_오면_실패한다() {
        assertThatThrownBy(() -> CsvReader.read("a\n\"값\"x\n"))
                .isInstanceOf(CsvSyntaxException.class)
                .satisfies(e -> assertThat(((CsvSyntaxException) e).recordNumber()).isEqualTo(2));
    }
}
