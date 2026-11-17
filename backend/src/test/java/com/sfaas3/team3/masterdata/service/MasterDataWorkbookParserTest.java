package com.sfaas3.team3.masterdata.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sfaas3.team3.masterdata.domain.MasterDataColumns;
import com.sfaas3.team3.masterdata.domain.MasterDataError;
import com.sfaas3.team3.masterdata.domain.MasterDataSet;
import com.sfaas3.team3.masterdata.domain.MasterDataSheets;
import com.sfaas3.team3.masterdata.domain.SheetSpec;
import com.sfaas3.team3.masterdata.repository.InMemoryMasterDataVersionStore;
import com.sfaas3.team3.masterdata.repository.MasterDataFileReader;
import com.sfaas3.team3.masterdata.support.MasterDataFixture;
import com.sfaas3.team3.masterdata.support.XlsxTestFiles;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** 기준정보 Excel 파서. 값 변환은 tools/master-data/xlsx2json.py의 clean()과 같아야 한다. */
class MasterDataWorkbookParserTest {

    static MasterDataSet real;
    static byte[] exported;

    final MasterDataWorkbookParser parser = new MasterDataWorkbookParser();

    @BeforeAll
    static void exportReal() {
        MasterDataCheck check = new MasterDataValidator(new MasterDataFileReader()).check(MasterDataFixture.REAL_DIR);
        assertThat(check.errors()).isEmpty();
        real = check.data();
        exported = new MasterDataExportService(new MasterDataQueryService(
                new InMemoryMasterDataVersionStore(real, Instant.EPOCH))).export();
    }

    // ---- 내보내기 왕복 ----

    @Test
    void 내보낸_파일을_읽으면_16개_시트가_JSON과_같은_열_값_자료형으로_돌아온다() {
        MasterDataWorkbookParser.Result r = parser.parse(exported);

        assertThat(r.errors()).isEmpty();
        assertThat(r.warnings()).isEmpty();
        assertThat(r.data().files()).containsExactlyElementsOf(MasterDataSheets.fileNames());
        for (SheetSpec spec : MasterDataSheets.ALL) {
            assertThat(r.data().sheet(spec.file()).sheet()).isEqualTo(spec.sheetName());
            assertThat(r.data().sheet(spec.file()).columns()).as(spec.file())
                    .isEqualTo(MasterDataColumns.of(spec))
                    .isEqualTo(real.sheet(spec.file()).columns());
            // Map.equals는 값의 자료형까지 본다(Integer 10 ≠ Double 10.0)
            assertThat(r.data().rows(spec.file())).as(spec.file()).isEqualTo(real.rows(spec.file()));
        }
        Map<String, Object> m1 = r.data().rows("zones.json").stream()
                .filter(z -> "M1".equals(z.get("zone_id"))).findFirst().orElseThrow();
        assertThat(m1.get("x")).isEqualTo(16.4);
        assertThat(m1.get("h")).isInstanceOf(Integer.class).isEqualTo(10);
        assertThat(r.rowNumbers().of("zones.json", 1)).isEqualTo(2); // 1행은 열 이름
    }

    @Test
    void 빈_행은_건너뛰고_오류에는_실제_Excel_행_번호를_쓴다() {
        byte[] file = XlsxTestFiles.editSheet(exported, "agvs.json", XlsxTestFiles.insertBlankRowBefore(3));

        MasterDataWorkbookParser.Result r = parser.parse(file);

        assertThat(r.errors()).isEmpty();
        assertThat(r.data().rows("agvs.json")).isEqualTo(real.rows("agvs.json"));
        assertThat(r.rowNumbers().of("agvs.json", 1)).isEqualTo(2);
        assertThat(r.rowNumbers().of("agvs.json", 2)).isEqualTo(4); // 3행은 빈 행
    }

    // ---- Excel이 저장한 형식 ----

    @Test
    void 공유_문자열_시각_서식_열_순서_빈_행_모르는_열과_시트를_읽는다() {
        // Excel이 저장하면: 문자열은 sharedStrings, 시각은 숫자 + 시각 서식, 정수도 6.0으로 적을 수 있다
        List<String> strings = List.of("note", "plan_id", "seq", "spec", "qty", "planned_start", "priority", "memo",
                "PLAN-1", "CARGO", "  보통 ", "", "WAV", "긴급", "메모 값");
        String sheet = sheetXml(
                row(1, s("A", 1, 0), s("B", 1, 1), s("C", 1, 2), s("D", 1, 3), s("E", 1, 4), s("F", 1, 5),
                        s("G", 1, 6), s("H", 1, 7)),
                row(2, s("A", 2, 11), s("B", 2, 8), n("C", 2, "1"), s("D", 2, 9), n("E", 2, "6.0"),
                        styled("F", 2, 1, "0.375"), s("G", 2, 10), s("H", 2, 14)),
                row(3, s("A", 3, 11)), // 빈 문자열만 있는 행 → 빈 행
                row(5, n("C", 5, "2"), s("B", 5, 8), s("D", 5, 12), n("E", 5, "2"),
                        styled("F", 5, 2, "0.5"), s("G", 5, 13)));
        byte[] file = workbook(Map.of("투입 계획", sheet, "메모", sheetXml()), strings,
                "<numFmts count=\"1\"><numFmt numFmtId=\"164\" formatCode=\"hh:mm\"/></numFmts>"
                        + "<cellXfs count=\"3\"><xf numFmtId=\"0\"/><xf numFmtId=\"21\"/><xf numFmtId=\"164\"/></cellXfs>");

        MasterDataWorkbookParser.Result r = parser.parse(file);

        List<Map<String, Object>> rows = r.data().rows("production_plan.json");
        assertThat(rows).hasSize(2);
        Map<String, Object> first = new LinkedHashMap<>();
        first.put("plan_id", "PLAN-1");
        first.put("seq", 1);
        first.put("spec", "CARGO");
        first.put("qty", 6);
        first.put("planned_start", "09:00:00");
        first.put("priority", "보통");
        first.put("note", null);
        assertThat(rows.get(0)).isEqualTo(first);
        assertThat(List.copyOf(rows.get(0).keySet())).isEqualTo(MasterDataColumns.of(MasterDataSheets.of(
                "production_plan.json").orElseThrow())); // 열 순서는 계약 순서
        assertThat(rows.get(1)).containsEntry("planned_start", "12:00:00").containsEntry("qty", 2);
        assertThat(r.rowNumbers().of("production_plan.json", 2)).isEqualTo(5);

        assertThat(r.errors()).hasSize(15).allSatisfy(e -> assertThat(e.reason()).isEqualTo("시트가 없습니다."));
        assertThat(r.warnings()).extracting(MasterDataError::sheet, MasterDataError::field)
                .containsExactlyInAnyOrder(
                        org.assertj.core.groups.Tuple.tuple("메모", null),
                        org.assertj.core.groups.Tuple.tuple("투입 계획", "memo"));
    }

    @Test
    void 필수_열이_없거나_열_이름이_겹치면_그_시트를_빼고_1행_오류를_낸다() {
        byte[] file = XlsxTestFiles.editSheet(exported, "agvs.json",
                XlsxTestFiles.replaceFirst(">home_station<", ">agv_id<"));

        MasterDataWorkbookParser.Result r = parser.parse(file);

        assertThat(r.data().has("agvs.json")).isFalse();
        assertThat(r.errors()).extracting(MasterDataError::file, MasterDataError::row, MasterDataError::field)
                .containsExactlyInAnyOrder(
                        org.assertj.core.groups.Tuple.tuple("agvs.json", 1, "agv_id"),
                        org.assertj.core.groups.Tuple.tuple("agvs.json", 1, "home_station"));
    }

    @Test
    void 수식_오류_칸은_그_칸의_오류로_알린다() {
        byte[] file = XlsxTestFiles.editSheet(exported, "agvs.json", XlsxTestFiles.replaceFirst(
                "t=\"n\"><v>20</v>", "t=\"e\"><f>1/0</f><v>#DIV/0!</v>"));

        MasterDataWorkbookParser.Result r = parser.parse(file);

        assertThat(r.errors()).singleElement().satisfies(e -> {
            assertThat(e.file()).isEqualTo("agvs.json");
            assertThat(e.row()).isEqualTo(2);
            assertThat(e.field()).isEqualTo("battery_low_pct");
            assertThat(e.reason()).contains("#DIV/0!");
        });
    }

    // ---- 읽을 수 없는 파일 ----

    @Test
    void 빈_파일_xlsx가_아닌_파일_손상된_파일은_읽을_수_없다() {
        assertUnreadable(new byte[0], "빈 파일");
        assertUnreadable("plan_id,seq\n".getBytes(), "xlsx");
        assertUnreadable(Arrays.copyOf(exported, 200), "손상");
        assertUnreadable(XlsxTestFiles.zip(Map.of("hello.txt", "x")), "xlsx");
        Map<String, String> brokenXml = XlsxTestFiles.unzip(exported);
        brokenXml.put(XlsxTestFiles.sheetPart("zones.json"), "<worksheet><sheetData><row>");
        assertUnreadable(XlsxTestFiles.zip(brokenXml), "손상");
    }

    @Test
    void 압축을_풀면_너무_큰_파일은_읽지_않는다() throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            zip.putNextEntry(new ZipEntry("xl/workbook.xml"));
            byte[] zeros = new byte[1024 * 1024];
            for (int i = 0; i <= MasterDataWorkbookParser.MAX_UNCOMPRESSED_BYTES / zeros.length; i++) {
                zip.write(zeros);
            }
            zip.closeEntry();
        }
        assertThat(out.size()).isLessThan(1024 * 1024); // 올린 파일은 작다
        assertUnreadable(out.toByteArray(), "너무 큽니다");
    }

    @Test
    void 외부_엔티티는_읽지_않는다() {
        Map<String, String> parts = XlsxTestFiles.unzip(exported);
        parts.put("xl/workbook.xml", "<?xml version=\"1.0\"?><!DOCTYPE x [<!ENTITY e SYSTEM \"file:///etc/passwd\">]>"
                + "<workbook xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\"><sheets>"
                + "<sheet name=\"&e;\" sheetId=\"1\" r:id=\"rId1\" xmlns:r=\"http://schemas.openxmlformats.org/"
                + "officeDocument/2006/relationships\"/></sheets></workbook>");
        assertThatThrownBy(() -> parser.parse(XlsxTestFiles.zip(parts)))
                .isInstanceOf(MasterDataWorkbookUnreadableException.class);
    }

    // ---- 값 변환 (xlsx2json clean, openpyxl from_excel) ----

    @Test
    void 숫자는_소수점_아래가_0이면_정수다() {
        assertThat(MasterDataWorkbookParser.cleanNumber(new BigDecimal("6.0"))).isEqualTo(6);
        assertThat(MasterDataWorkbookParser.cleanNumber(new BigDecimal("1E3"))).isEqualTo(1000);
        assertThat(MasterDataWorkbookParser.cleanNumber(new BigDecimal("3000000000"))).isEqualTo(3_000_000_000L);
        assertThat(MasterDataWorkbookParser.cleanNumber(new BigDecimal("16.4"))).isEqualTo(16.4);
        assertThat(MasterDataWorkbookParser.cleanNumber(new BigDecimal("16.399999999999999"))).isEqualTo(16.4);
    }

    @Test
    void 날짜_시각_서식의_숫자는_isoformat_문자열이다() {
        assertThat(MasterDataWorkbookParser.excelDate(0.375, false)).isEqualTo("09:00:00");
        assertThat(MasterDataWorkbookParser.excelDate(0, false)).isEqualTo("00:00:00");
        assertThat(MasterDataWorkbookParser.excelDate(46343.5, false)).isEqualTo("2026-11-17T12:00:00");
        assertThat(MasterDataWorkbookParser.excelDate(44881, true)).isEqualTo("2026-11-17T00:00:00");
        assertThat(MasterDataWorkbookParser.isDateFormat("yyyy-mm-dd")).isTrue();
        assertThat(MasterDataWorkbookParser.isDateFormat("[h]:mm:ss")).isTrue();
        assertThat(MasterDataWorkbookParser.isDateFormat("0.00")).isFalse();
        assertThat(MasterDataWorkbookParser.isDateFormat("[Red]0.0;\"day\"0")).isFalse();
    }

    // ---- 도우미 ----

    private void assertUnreadable(byte[] file, String reason) {
        assertThatThrownBy(() -> parser.parse(file))
                .isInstanceOf(MasterDataWorkbookUnreadableException.class)
                .hasMessageContaining(reason);
    }

    private static String s(String col, int row, int sharedIndex) {
        return "<c r=\"" + col + row + "\" t=\"s\"><v>" + sharedIndex + "</v></c>";
    }

    private static String n(String col, int row, String value) {
        return "<c r=\"" + col + row + "\"><v>" + value + "</v></c>";
    }

    private static String styled(String col, int row, int style, String value) {
        return "<c r=\"" + col + row + "\" s=\"" + style + "\"><v>" + value + "</v></c>";
    }

    private static String row(int r, String... cells) {
        return "<row r=\"" + r + "\">" + String.join("", cells) + "</row>";
    }

    private static String sheetXml(String... rows) {
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?><worksheet xmlns=\""
                + "http://schemas.openxmlformats.org/spreadsheetml/2006/main\"><sheetData>"
                + String.join("", rows) + "</sheetData></worksheet>";
    }

    /** Excel이 저장한 것과 같은 구조(공유 문자열·서식 부품, 관계 파일)의 통합 문서 */
    private static byte[] workbook(Map<String, String> sheets, List<String> strings, String styles) {
        String main = "http://schemas.openxmlformats.org/spreadsheetml/2006/main";
        String rel = "http://schemas.openxmlformats.org/officeDocument/2006/relationships";
        Map<String, String> parts = new HashMap<>();
        StringBuilder wb = new StringBuilder("<workbook xmlns=\"" + main + "\" xmlns:r=\"" + rel + "\"><sheets>");
        StringBuilder rels = new StringBuilder("<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">");
        int i = 0;
        for (Map.Entry<String, String> sheet : new java.util.TreeMap<>(sheets).entrySet()) {
            i++;
            wb.append("<sheet name=\"").append(sheet.getKey()).append("\" sheetId=\"").append(i)
                    .append("\" r:id=\"rId").append(i).append("\"/>");
            rels.append("<Relationship Id=\"rId").append(i).append("\" Type=\"").append(rel)
                    .append("/worksheet\" Target=\"/xl/worksheets/sheet").append(i).append(".xml\"/>");
            parts.put("xl/worksheets/sheet" + i + ".xml", sheet.getValue());
        }
        rels.append("<Relationship Id=\"rS\" Type=\"").append(rel).append("/sharedStrings\" Target=\"sharedStrings.xml\"/>")
                .append("<Relationship Id=\"rT\" Type=\"").append(rel).append("/styles\" Target=\"styles.xml\"/>")
                .append("</Relationships>");
        parts.put("xl/workbook.xml", wb.append("</sheets></workbook>").toString());
        parts.put("xl/_rels/workbook.xml.rels", rels.toString());
        StringBuilder sst = new StringBuilder("<sst xmlns=\"" + main + "\">");
        for (String text : strings) {
            // 두 번째 run과 윗주(rPh)가 있어도 본문 run만 잇는다
            sst.append("<si><r><t xml:space=\"preserve\">").append(text).append("</t></r>")
                    .append("<rPh sb=\"0\" eb=\"1\"><t>윗주</t></rPh></si>");
        }
        parts.put("xl/sharedStrings.xml", sst.append("</sst>").toString());
        parts.put("xl/styles.xml", "<styleSheet xmlns=\"" + main + "\">" + styles + "</styleSheet>");
        parts.put("_rels/.rels", "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">"
                + "<Relationship Id=\"rId1\" Type=\"" + rel + "/officeDocument\" Target=\"xl/workbook.xml\"/></Relationships>");
        parts.put("[Content_Types].xml", "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\"/>");
        return XlsxTestFiles.zip(parts);
    }
}
