package com.sfaas3.team3.masterdata.service;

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

    /** JSON 객체 순서와 DB jsonb 키 순서에 기대지 않는 원본 기준정보 columns 계약. */
    private static final Map<String, List<String>> COLUMNS = Map.ofEntries(
            Map.entry("zones.json", List.of("zone_id", "zone_name", "zone_type", "line_group", "seq",
                    "cycle_sec", "actor", "stop_cause", "x", "y", "w", "h", "source", "note")),
            Map.entry("nodes.json", List.of("node_id", "x", "y", "kind", "network", "label", "station_id")),
            Map.entry("edges.json", List.of("from_node", "to_node", "network", "length_m", "direction", "traffic_zone")),
            Map.entry("stations.json", List.of("station_id", "station_name", "station_type", "zone_id", "agv_kind",
                    "equip_id", "capacity", "x", "y", "note", "node_id")),
            Map.entry("equipment.json", List.of("equip_id", "equip_name", "equip_type", "zone_id", "qty", "task",
                    "material", "data_source", "signals", "protocol", "endpoint", "das", "basis", "tbd")),
            Map.entry("tags.json", List.of("equip_id", "item", "address", "dtype", "unit", "mode", "period", "access", "tbd")),
            Map.entry("agvs.json", List.of("agv_id", "agv_kind", "job", "home_station", "charge_zone", "battery_low_pct",
                    "battery_full_pct", "speed_empty_mps", "speed_loaded_mps", "max_load_kg", "comm", "note")),
            Map.entry("specs.json", List.of("spec_code", "spec_name", "ratio", "units_per_hour_at_29", "default_cell",
                    "overflow_cell", "step_count", "note")),
            Map.entry("routing.json", List.of("seq", "zone_id", "task_name", "has_start_time", "has_result", "applies_to", "note")),
            Map.entry("kits.json", List.of("kit_code", "kit_name", "spec_code", "cells", "per_vehicle", "supply_route", "tbd")),
            Map.entry("inventory_policy.json", List.of("zone_id", "kit_code", "init_stock", "max_stock", "reorder_point",
                    "supply_qty", "reference")),
            Map.entry("codes.json", List.of("code_group", "code", "code_name", "level_or_rule", "basis")),
            Map.entry("settings.json", List.of("item", "value", "unit", "basis", "tbd")),
            Map.entry("production_plan.json", List.of("plan_id", "seq", "spec", "qty", "planned_start", "priority", "note")),
            Map.entry("routes.json", List.of("route_id", "from_station", "to_station", "purpose", "agv_kind", "length_m",
                    "direction", "note")),
            Map.entry("route_matrix.json", List.of("from_station", "to_station", "network", "length_m",
                    "time_empty_s (1.2 m/s)", "time_loaded_s (1.0 m/s)", "node_path")));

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
                for (int i = 0; i < MasterDataSheets.ALL.size(); i++) {
                    SheetSpec spec = MasterDataSheets.ALL.get(i);
                    write(zip, "xl/worksheets/sheet" + (i + 1) + ".xml", worksheet(spec));
                }
            }
            return bytes.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("기준정보 Excel 파일을 만들 수 없습니다.", e);
        }
    }

    private String worksheet(SheetSpec spec) {
        List<String> columns = columns(spec);
        List<Map<String, Object>> rows = queryService.rows(sheetKey(spec));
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
        List<String> columns = COLUMNS.get(spec.file());
        if (columns == null) {
            throw new IllegalStateException("Excel 열 계약이 없는 기준정보 시트: " + spec.file());
        }
        return columns;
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
