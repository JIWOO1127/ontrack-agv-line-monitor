package com.sfaas3.team3.masterdata.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sfaas3.team3.masterdata.domain.MasterDataSheets;
import com.sfaas3.team3.masterdata.repository.MasterDataFileReader;
import com.sfaas3.team3.masterdata.support.FakeMasterDataReader;
import com.sfaas3.team3.masterdata.support.MasterDataFixture;
import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

class MasterDataExportServiceTest {

    @Test
    void 현재_활성_기준정보를_16개_시트의_열_계약대로_xlsx로_만든다() throws Exception {
        Map<String, Object> row = new HashMap<>();
        row.put("note", null);
        row.put("cycle_sec", 124);
        row.put("zone_name", "  메인 <01> & A\r\n");
        row.put("zone_id", "001");
        row.put("source", "=A1");
        FakeMasterDataReader reader = FakeMasterDataReader.empty()
                .put("zones.json", java.util.List.of(row));
        MasterDataExportService service = new MasterDataExportService(new MasterDataQueryService(reader));

        Map<String, byte[]> entries = unzip(service.export());

        assertThat(entries).containsKeys("[Content_Types].xml", "xl/workbook.xml", "xl/worksheets/sheet1.xml");
        Document workbook = xml(entries.get("xl/workbook.xml"));
        NodeList sheets = workbook.getElementsByTagNameNS("*", "sheet");
        assertThat(sheets.getLength()).isEqualTo(16);
        assertThat(((Element) sheets.item(0)).getAttribute("name")).isEqualTo("구역");
        assertThat(((Element) sheets.item(15)).getAttribute("name")).isEqualTo("구간 거리표");

        Document zones = xml(entries.get("xl/worksheets/sheet1.xml"));
        assertThat(cell(zones, "A1")).isEqualTo("zone_id");
        assertThat(cell(zones, "B1")).isEqualTo("zone_name");
        assertThat(cell(zones, "A2")).isEqualTo("001");
        assertThat(cellType(zones, "A2")).isEqualTo("inlineStr");
        assertThat(cell(zones, "B2")).isEqualTo("  메인 <01> & A\r\n");
        assertThat(cell(zones, "F2")).isEqualTo("124");
        assertThat(cellType(zones, "F2")).isEqualTo("n");
        assertThat(cell(zones, "M2")).isEqualTo("=A1");
        assertThat(cellType(zones, "M2")).isEqualTo("inlineStr");
        assertThat(cell(zones, "N2")).isNull();
    }

    @Test
    void 같은_활성_데이터는_같은_바이트로_내보낸다() {
        MasterDataExportService service = new MasterDataExportService(
                new MasterDataQueryService(FakeMasterDataReader.real()));

        assertThat(service.export()).isEqualTo(service.export());
    }

    @Test
    void 내보내기_열_메타데이터는_원본_JSON_columns와_같다() throws Exception {
        MasterDataFileReader.ReadResult source = new MasterDataFileReader().read(MasterDataFixture.REAL_DIR);
        MasterDataExportService service = new MasterDataExportService(
                new MasterDataQueryService(FakeMasterDataReader.empty()));

        Map<String, byte[]> entries = unzip(service.export());

        for (int i = 0; i < MasterDataSheets.ALL.size(); i++) {
            var spec = MasterDataSheets.ALL.get(i);
            Document sheet = xml(entries.get("xl/worksheets/sheet" + (i + 1) + ".xml"));
            assertThat(header(sheet)).as(spec.file()).containsExactlyElementsOf(source.data().sheet(spec.file()).columns());
        }
    }

    @Test
    void 계약에_없는_값_종류와_유한하지_않은_숫자는_거부한다() {
        FakeMasterDataReader unsupported = FakeMasterDataReader.empty()
                .put("zones.json", List.of(Map.of("zone_id", true)));
        FakeMasterDataReader nonFinite = FakeMasterDataReader.empty()
                .put("zones.json", List.of(Map.of("x", Double.NaN)));

        assertThatThrownBy(() -> new MasterDataExportService(new MasterDataQueryService(unsupported)).export())
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("지원하지 않는 값");
        assertThatThrownBy(() -> new MasterDataExportService(new MasterDataQueryService(nonFinite)).export())
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Excel에 쓸 수 없는 숫자");
    }

    @Test
    void XML에_쓸_수_없는_제어문자는_손상된_파일_대신_오류로_거부한다() {
        FakeMasterDataReader reader = FakeMasterDataReader.empty()
                .put("zones.json", List.of(Map.of("zone_id", "M1\u000B")));

        assertThatThrownBy(() -> new MasterDataExportService(new MasterDataQueryService(reader)).export())
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("U+B");
    }

    @Test
    void 빈_활성_데이터셋도_헤더가_있는_열_계약으로_내보낸다() throws Exception {
        MasterDataExportService service = new MasterDataExportService(
                new MasterDataQueryService(FakeMasterDataReader.empty()));

        Map<String, byte[]> entries = unzip(service.export());

        Document zones = xml(entries.get("xl/worksheets/sheet1.xml"));
        assertThat(zones.getElementsByTagNameNS("*", "row").getLength()).isEqualTo(1);
        assertThat(cell(zones, "A1")).isEqualTo("zone_id");
        assertThat(cell(zones, "N1")).isEqualTo("note");
    }

    private static Map<String, byte[]> unzip(byte[] bytes) throws Exception {
        Map<String, byte[]> entries = new HashMap<>();
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                entries.put(entry.getName(), zip.readAllBytes());
            }
        }
        return entries;
    }

    private static Document xml(byte[] bytes) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        return factory.newDocumentBuilder().parse(new ByteArrayInputStream(bytes));
    }

    private static String cell(Document document, String reference) {
        Element cell = findCell(document, reference);
        if (cell == null || cell.getTextContent().isEmpty()) {
            return null;
        }
        return cell.getTextContent();
    }

    private static String cellType(Document document, String reference) {
        Element cell = findCell(document, reference);
        return cell == null ? null : cell.getAttribute("t");
    }

    private static List<String> header(Document document) {
        List<String> values = new ArrayList<>();
        NodeList cells = document.getElementsByTagNameNS("*", "c");
        for (int i = 0; i < cells.getLength(); i++) {
            Element cell = (Element) cells.item(i);
            if (cell.getAttribute("r").endsWith("1")) {
                values.add(cell.getTextContent());
            }
        }
        return values;
    }

    private static Element findCell(Document document, String reference) {
        NodeList cells = document.getElementsByTagNameNS("*", "c");
        for (int i = 0; i < cells.getLength(); i++) {
            Element cell = (Element) cells.item(i);
            if (reference.equals(cell.getAttribute("r"))) {
                return cell;
            }
        }
        return null;
    }
}
