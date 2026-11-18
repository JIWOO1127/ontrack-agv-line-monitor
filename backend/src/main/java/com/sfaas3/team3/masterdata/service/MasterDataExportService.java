package com.sfaas3.team3.masterdata.service;

import com.sfaas3.team3.masterdata.domain.MasterDataColumns;
import com.sfaas3.team3.masterdata.domain.MasterDataSheets;
import com.sfaas3.team3.masterdata.domain.SheetSpec;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.springframework.stereotype.Service;

/** 현재 활성 기준정보를 원본 16개 시트 계약과 같은 순서의 XLSX 통합 문서로 만든다. */
@Service
public class MasterDataExportService {

    private static final String SPREADSHEET_NS = "http://schemas.openxmlformats.org/spreadsheetml/2006/main";
    private static final String RELATIONSHIP_NS = "http://schemas.openxmlformats.org/officeDocument/2006/relationships";

    private final MasterDataQueryService queryService;

    public MasterDataExportService(MasterDataQueryService queryService) {
        this.queryService = queryService;
    }

    public byte[] export() {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (ZipOutputStream zip = new ZipOutputStream(bytes, StandardCharsets.UTF_8)) {
                write(zip, "[Content_Types].xml", contentTypes());
                write(zip, "_rels/.rels", packageRelationships());
                write(zip, "xl/workbook.xml", workbook());
                write(zip, "xl/_rels/workbook.xml.rels", workbookRelationships());
                MasterDataQueryService version = queryService.snapshot(); // 16개 시트를 같은 버전에서
                for (int i = 0; i < MasterDataSheets.ALL.size(); i++) {
                    SheetSpec spec = MasterDataSheets.ALL.get(i);
                    write(zip, "xl/worksheets/sheet" + (i + 1) + ".xml", worksheet(spec, version));
                }
            }
            return bytes.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("기준정보 Excel 파일을 만들 수 없습니다.", e);
        }
    }

    private String worksheet(SheetSpec spec, MasterDataQueryService version) {
        List<String> columns = columns(spec);
        List<Map<String, Object>> rows = version.rows(sheetKey(spec));
        StringBuilder xml = new StringBuilder(4096);
        xml.append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>")
                .append("<worksheet xmlns=\"").append(SPREADSHEET_NS).append("\"><sheetData>");
        appendRow(xml, 1, columns, null);
        for (int i = 0; i < rows.size(); i++) {
            appendRow(xml, i + 2, columns, rows.get(i));
        }
        return xml.append("</sheetData></worksheet>").toString();
    }

    private static void appendRow(StringBuilder xml, int rowNumber, List<String> columns, Map<String, Object> data) {
        xml.append("<row r=\"").append(rowNumber).append("\">");
        for (int i = 0; i < columns.size(); i++) {
            Object value = data == null ? columns.get(i) : data.get(columns.get(i));
            appendCell(xml, cellReference(i, rowNumber), value);
        }
        xml.append("</row>");
    }

    private static void appendCell(StringBuilder xml, String reference, Object value) {
        if (value == null) {
            xml.append("<c r=\"").append(reference).append("\"/>");
            return;
        }
        if (value instanceof Number number) {
            String text = numberText(number);
            xml.append("<c r=\"").append(reference).append("\" t=\"n\"><v>")
                    .append(text).append("</v></c>");
            return;
        }
        if (!(value instanceof String text)) {
            throw new IllegalArgumentException("Excel 내보내기에서 지원하지 않는 값 종류입니다: "
                    + value.getClass().getName());
        }
        validateXmlText(text);
        xml.append("<c r=\"").append(reference).append("\" t=\"inlineStr\"><is><t xml:space=\"preserve\">")
                .append(escape(text)).append("</t></is></c>");
    }

    private static String numberText(Number number) {
        if (number instanceof Double doubleValue && !Double.isFinite(doubleValue)
                || number instanceof Float floatValue && !Float.isFinite(floatValue)) {
            throw new IllegalArgumentException("Excel에 쓸 수 없는 숫자입니다: " + number);
        }
        return new BigDecimal(number.toString()).toPlainString();
    }

    private static String workbook() {
        StringBuilder xml = new StringBuilder();
        xml.append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>")
                .append("<workbook xmlns=\"").append(SPREADSHEET_NS).append("\" xmlns:r=\"")
                .append(RELATIONSHIP_NS).append("\"><sheets>");
        for (int i = 0; i < MasterDataSheets.ALL.size(); i++) {
            xml.append("<sheet name=\"").append(escapeAttribute(MasterDataSheets.ALL.get(i).sheetName()))
                    .append("\" sheetId=\"").append(i + 1).append("\" r:id=\"rId").append(i + 1).append("\"/>");
        }
        return xml.append("</sheets></workbook>").toString();
    }

    private static String workbookRelationships() {
        StringBuilder xml = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>")
                .append("<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">");
        for (int i = 0; i < MasterDataSheets.ALL.size(); i++) {
            xml.append("<Relationship Id=\"rId").append(i + 1)
                    .append("\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet\"")
                    .append(" Target=\"worksheets/sheet").append(i + 1).append(".xml\"/>");
        }
        return xml.append("</Relationships>").toString();
    }

    private static String contentTypes() {
        StringBuilder xml = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>")
                .append("<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">")
                .append("<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>")
                .append("<Default Extension=\"xml\" ContentType=\"application/xml\"/>")
                .append("<Override PartName=\"/xl/workbook.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml\"/>");
        for (int i = 0; i < MasterDataSheets.ALL.size(); i++) {
            xml.append("<Override PartName=\"/xl/worksheets/sheet").append(i + 1)
                    .append(".xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml\"/>");
        }
        return xml.append("</Types>").toString();
    }

    private static String packageRelationships() {
        return "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                + "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">"
                + "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\""
                + " Target=\"xl/workbook.xml\"/></Relationships>";
    }

    private static void write(ZipOutputStream zip, String name, String content) throws IOException {
        ZipEntry entry = new ZipEntry(name);
        entry.setTime(0);
        zip.putNextEntry(entry);
        zip.write(content.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    private static List<String> columns(SheetSpec spec) {
        return MasterDataColumns.of(spec);
    }

    private static String sheetKey(SheetSpec spec) {
        return spec.file().substring(0, spec.file().length() - ".json".length());
    }

    private static String cellReference(int columnIndex, int rowNumber) {
        StringBuilder column = new StringBuilder();
        for (int n = columnIndex + 1; n > 0; n = (n - 1) / 26) {
            column.append((char) ('A' + (n - 1) % 26));
        }
        return column.reverse().append(rowNumber).toString();
    }

    private static String escape(String text) {
        // XML 리더의 줄 끝 정규화로 CR/CRLF 원문이 LF로 바뀌지 않게 한다.
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\r", "&#13;");
    }

    private static void validateXmlText(String text) {
        for (int offset = 0; offset < text.length(); ) {
            int codePoint = text.codePointAt(offset);
            if (codePoint != 0x9 && codePoint != 0xA && codePoint != 0xD
                    && (codePoint < 0x20 || codePoint > 0xD7FF && codePoint < 0xE000
                    || codePoint > 0xFFFD && codePoint < 0x10000 || codePoint > 0x10FFFF)) {
                throw new IllegalArgumentException("Excel XML에 쓸 수 없는 문자가 있습니다: U+"
                        + Integer.toHexString(codePoint).toUpperCase());
            }
            offset += Character.charCount(codePoint);
        }
    }

    private static String escapeAttribute(String text) {
        return escape(text).replace("\"", "&quot;").replace("'", "&apos;");
    }
}
