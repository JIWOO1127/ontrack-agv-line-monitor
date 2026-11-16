package com.sfaas3.team3.masterdata.repository;

import com.sfaas3.team3.masterdata.domain.MasterDataError;
import com.sfaas3.team3.masterdata.domain.MasterDataSet;
import com.sfaas3.team3.masterdata.domain.MasterDataSheets;
import com.sfaas3.team3.masterdata.domain.SheetData;
import com.sfaas3.team3.masterdata.domain.SheetSpec;
import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.core.JacksonException;
import tools.jackson.core.TokenStreamLocation;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 기준정보 폴더에서 필수 파일 16개를 읽고 파일 형식({"sheet","columns","rows"})을 검사한다.
 * 시트 사이의 참조는 보지 않는다(MasterDataValidator). 오류가 있어도 멈추지 않고 모두 모은다.
 */
public class MasterDataFileReader {

    private static final List<String> TOP_FIELDS = List.of("sheet", "columns", "rows");

    private final JsonMapper mapper = JsonMapper.builder().build();

    public record ReadResult(MasterDataSet data, List<MasterDataError> errors) {
    }

    public ReadResult read(Path dir) {
        List<MasterDataError> errors = new ArrayList<>();
        Map<String, SheetData> sheets = new LinkedHashMap<>();
        if (!Files.isDirectory(dir)) {
            errors.add(MasterDataError.ofFile(dir.toAbsolutePath().normalize().toString(), null, null,
                    "기준정보 폴더가 없다 (설정: ontrack.master-data.dir / 환경 변수 MASTER_DATA_DIR)"));
            return new ReadResult(new MasterDataSet(sheets), errors);
        }
        for (SheetSpec spec : MasterDataSheets.ALL) {
            SheetData sheet = readFile(dir, spec.file(), errors);
            if (sheet != null) {
                sheets.put(spec.file(), sheet);
            }
        }
        return new ReadResult(new MasterDataSet(sheets), errors);
    }

    private SheetData readFile(Path dir, String file, List<MasterDataError> errors) {
        Path path = dir.resolve(file);
        if (!Files.isRegularFile(path)) {
            errors.add(MasterDataError.ofFile(file, null, null,
                    "필수 파일이 없다: " + path.toAbsolutePath().normalize()));
            return null;
        }
        JsonNode root;
        try {
            root = mapper.readTree(Files.readString(path, StandardCharsets.UTF_8));
        } catch (CharacterCodingException e) {
            errors.add(MasterDataError.ofFile(file, null, null, "UTF-8로 읽을 수 없다"));
            return null;
        } catch (IOException e) {
            errors.add(MasterDataError.ofFile(file, null, null, "파일을 읽을 수 없다: " + e.getMessage()));
            return null;
        } catch (JacksonException e) {
            errors.add(MasterDataError.ofFile(file, null, null, "JSON 형식이 틀렸다" + where(e) + ": " + e.getOriginalMessage()));
            return null;
        }
        return toSheet(file, root, errors);
    }

    private static String where(JacksonException e) {
        TokenStreamLocation loc = e.getLocation();
        if (loc == null || loc.getLineNr() < 0) {
            return "";
        }
        return " (" + loc.getLineNr() + "줄 " + loc.getColumnNr() + "칸)";
    }

    private static SheetData toSheet(String file, JsonNode root, List<MasterDataError> errors) {
        if (root == null || !root.isObject()) {
            errors.add(MasterDataError.ofFile(file, null, null, "최상위가 JSON 객체가 아니다"));
            return null;
        }
        int before = errors.size();
        JsonNode sheetNode = root.get("sheet");
        String sheet = sheetNode != null && sheetNode.isString() && !sheetNode.stringValue().isBlank()
                ? sheetNode.stringValue() : null;
        if (sheet == null) {
            errors.add(MasterDataError.ofFile(file, null, "sheet", "시트 이름(문자열)이 없다"));
        }
        List<String> extra = root.propertyNames().stream().filter(n -> !TOP_FIELDS.contains(n)).toList();
        if (!extra.isEmpty()) {
            errors.add(MasterDataError.ofFile(file, sheet, null, "모르는 최상위 필드: " + extra));
        }
        List<String> columns = columns(file, sheet, root.get("columns"), errors);
        JsonNode rowsNode = root.get("rows");
        if (rowsNode == null || !rowsNode.isArray()) {
            errors.add(MasterDataError.ofFile(file, sheet, "rows", "rows(배열)가 없다"));
        }
        if (errors.size() > before) {
            return null; // 파일 구조가 틀리면 행은 보지 않는다
        }
        if (rowsNode.isEmpty()) {
            errors.add(MasterDataError.ofFile(file, sheet, "rows", "행이 없다"));
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        int rowNo = 0;
        for (JsonNode rowNode : rowsNode) {
            rowNo++;
            rows.add(toRow(file, sheet, rowNo, columns, rowNode, errors));
        }
        return new SheetData(file, sheet, columns, rows);
    }

    private static List<String> columns(String file, String sheet, JsonNode node, List<MasterDataError> errors) {
        if (node == null || !node.isArray()) {
            errors.add(MasterDataError.ofFile(file, sheet, "columns", "columns(배열)가 없다"));
            return List.of();
        }
        List<String> columns = new ArrayList<>();
        for (JsonNode c : node) {
            if (!c.isString() || c.stringValue().isBlank()) {
                errors.add(MasterDataError.ofFile(file, sheet, "columns", "열 이름은 빈칸이 아닌 문자열이어야 한다: " + c));
                return List.of();
            }
            columns.add(c.stringValue());
        }
        if (new HashSet<>(columns).size() != columns.size()) {
            errors.add(MasterDataError.ofFile(file, sheet, "columns", "열 이름이 겹친다: " + columns));
        }
        return columns;
    }

    private static Map<String, Object> toRow(String file, String sheet, int rowNo, List<String> columns,
            JsonNode rowNode, List<MasterDataError> errors) {
        Map<String, Object> row = new LinkedHashMap<>();
        if (!rowNode.isObject()) {
            errors.add(new MasterDataError(file, sheet, rowNo, null, null, "행이 JSON 객체가 아니다"));
            return Collections.unmodifiableMap(row);
        }
        List<String> names = new ArrayList<>(rowNode.propertyNames());
        if (!names.equals(columns)) {
            errors.add(new MasterDataError(file, sheet, rowNo, null, null,
                    "행의 열이 columns와 다르다: " + names));
        }
        for (Map.Entry<String, JsonNode> e : rowNode.properties()) {
            JsonNode v = e.getValue();
            if (v.isNull()) {
                row.put(e.getKey(), null);
            } else if (v.isString()) {
                row.put(e.getKey(), v.stringValue());
            } else if (v.isIntegralNumber() || v.isFloatingPointNumber()) {
                row.put(e.getKey(), v.isFloatingPointNumber() ? (Object) v.doubleValue() : v.numberValue());
            } else if (v.isBoolean()) {
                row.put(e.getKey(), v.booleanValue());
            } else {
                errors.add(new MasterDataError(file, sheet, rowNo, null, e.getKey(),
                        "값은 문자열·숫자·null만 된다(배열·객체 불가)"));
                row.put(e.getKey(), null);
            }
        }
        return Collections.unmodifiableMap(row);
    }
}
