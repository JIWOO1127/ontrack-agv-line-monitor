package com.sfaas3.team3.masterdata.service;

import com.sfaas3.team3.masterdata.domain.MasterDataColumns;
import com.sfaas3.team3.masterdata.domain.MasterDataError;
import com.sfaas3.team3.masterdata.domain.MasterDataSet;
import com.sfaas3.team3.masterdata.domain.MasterDataSheets;
import com.sfaas3.team3.masterdata.domain.RowNumbers;
import com.sfaas3.team3.masterdata.domain.SheetData;
import com.sfaas3.team3.masterdata.domain.SheetSpec;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

/**
 * 기준정보 Excel(.xlsx) 업로드를 시트 16개(MasterDataSet)로 읽는다. 시트 사이 규칙은 보지 않는다(MasterDataValidator).
 * 새 라이브러리 없이 JDK의 zip·StAX로 읽는다(내보내기 MasterDataExportService도 같은 방식으로 쓴다).
 *
 * <p>값 변환은 tools/master-data/xlsx2json.py의 clean()과 같다. 그래야 JSON 원본과 같은 자료형이 된다.
 * <ul>
 *   <li>숫자: 소수점 아래가 0이면 정수(Integer, 범위를 넘으면 Long), 아니면 Double</li>
 *   <li>문자열: 앞뒤 공백을 지우고, 비면 null. 빈 칸도 null</li>
 *   <li>날짜·시각 서식의 숫자: 1 미만이면 "HH:mm:ss", 아니면 "yyyy-MM-ddTHH:mm:ss"(Python isoformat)</li>
 *   <li>수식: 저장된 계산 값. 수식 오류(#N/A 등)는 오류로 알린다(변환기는 문자열로 둔다)</li>
 * </ul>
 * 1행은 열 이름, 2행부터 데이터다. 모든 칸이 빈 행은 건너뛴다. 오류의 행 번호는 실제 Excel 행 번호다.
 * 열은 이름으로 찾으므로 순서가 달라도 되고, 행은 열 계약(MasterDataColumns) 순서로 만든다.
 * 오류가 있어도 멈추지 않고 모두 모은다. 파일을 아예 열 수 없을 때만 MasterDataWorkbookUnreadableException.
 */
public class MasterDataWorkbookParser {

    /** 압축을 푼 전체 크기 제한. 지금 내보내기 파일은 이것의 1/100도 안 된다(MasterDataImportApiTest에서 확인) */
    static final long MAX_UNCOMPRESSED_BYTES = 32L * 1024 * 1024;
    static final int MAX_ENTRIES = 1_000;

    private static final String NOT_XLSX = "Excel 통합 문서(.xlsx)가 아닙니다.";
    private static final String BROKEN = "Excel 파일이 손상되어 읽을 수 없습니다.";
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss");
    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");
    private static final LocalDate WINDOWS_EPOCH = LocalDate.of(1899, 12, 30);
    private static final LocalDate MAC_EPOCH = LocalDate.of(1904, 1, 1);
    private static final long DAY_MILLIS = 86_400_000L;
    /** openpyxl BUILTIN_FORMATS 중 날짜·시각 (14~22, 45~47) */
    private static final Set<Integer> BUILTIN_DATE_FORMATS = Set.of(14, 15, 16, 17, 18, 19, 20, 21, 22, 45, 46, 47);
    /** openpyxl is_date_format과 같다: 따옴표 문자열, [색] 같은 괄호(경과 시간 [h][m][s] 제외), 이스케이프를 지우고 본다 */
    private static final Pattern FORMAT_STRIP = Pattern.compile("\\[(?![hms])[^\\]]*\\]|\"[^\"]*\"|\\\\.|_.|\\*.",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern FORMAT_DATE = Pattern.compile("[dmyhs]", Pattern.CASE_INSENSITIVE);

    /**
     * @param data       읽은 시트. 구조(시트·열 이름)가 틀린 시트는 빠진다
     * @param errors     기준정보로 쓸 수 없는 문제(시트 없음, 필수 열 없음, 행 없음, 수식 오류)
     * @param warnings   무시하고 넘어간 것(모르는 시트·열, 열 이름 없는 칸의 값)
     * @param rowNumbers rows 순서 → 실제 Excel 행 번호
     */
    public record Result(MasterDataSet data, List<MasterDataError> errors, List<MasterDataError> warnings,
            RowNumbers rowNumbers) {
    }

    public Result parse(byte[] bytes) {
        Package pkg = new Package(unzip(bytes));
        String workbookPath = pkg.officeDocument();
        Map<String, Relationship> workbookRels = pkg.relationships(workbookPath);
        WorkbookInfo workbook = readWorkbook(pkg.require(workbookPath));
        List<String> sharedStrings = pkg.findByType(workbookRels, "/sharedStrings")
                .map(path -> readSharedStrings(pkg.require(path))).orElse(List.of());
        boolean[] dateStyles = pkg.findByType(workbookRels, "/styles")
                .map(path -> readDateStyles(pkg.require(path))).orElse(new boolean[0]);
        CellReader cells = new CellReader(sharedStrings, dateStyles, workbook.date1904());

        List<MasterDataError> errors = new ArrayList<>();
        List<MasterDataError> warnings = new ArrayList<>();
        Map<String, SheetData> sheets = new LinkedHashMap<>();
        Map<String, List<Integer>> excelRows = new HashMap<>();
        Map<String, String> partByName = new LinkedHashMap<>();
        for (Map.Entry<String, String> sheet : workbook.sheets().entrySet()) {
            Relationship rel = workbookRels.get(sheet.getValue());
            partByName.put(sheet.getKey(), rel == null ? null : rel.target());
            if (MasterDataSheets.ALL.stream().noneMatch(s -> s.sheetName().equals(sheet.getKey()))) {
                warnings.add(new MasterDataError(null, sheet.getKey(), null, null, null,
                        "기준정보 시트가 아니라 무시합니다."));
            }
        }
        for (SheetSpec spec : MasterDataSheets.ALL) {
            if (!partByName.containsKey(spec.sheetName())) {
                errors.add(new MasterDataError(spec.file(), spec.sheetName(), null, null, null, "시트가 없습니다."));
                continue;
            }
            String part = partByName.get(spec.sheetName());
            if (part == null || !pkg.has(part)) {
                throw new MasterDataWorkbookUnreadableException(BROKEN);
            }
            List<RawRow> raw = readWorksheet(pkg.require(part), cells);
            List<Integer> rowNos = new ArrayList<>();
            SheetData data = toSheet(spec, raw, rowNos, errors, warnings);
            if (data != null) {
                sheets.put(spec.file(), data);
                excelRows.put(spec.file(), List.copyOf(rowNos));
            }
        }
        RowNumbers rowNumbers = (file, index) -> {
            List<Integer> rows = excelRows.get(file);
            return rows != null && index >= 1 && index <= rows.size() ? rows.get(index - 1) : index;
        };
        return new Result(new MasterDataSet(sheets), errors, warnings, rowNumbers);
    }

    // ---------- 시트 → 기준정보 행 ----------

    private static SheetData toSheet(SheetSpec spec, List<RawRow> raw, List<Integer> rowNos,
            List<MasterDataError> errors, List<MasterDataError> warnings) {
        List<String> contract = MasterDataColumns.of(spec);
        RawRow headerRow = raw.stream().filter(r -> r.rowNo() == 1).findFirst().orElse(null);
        Map<Integer, String> header = new HashMap<>();
        Set<Integer> namedColumns = new java.util.HashSet<>(); // 이름이 있는 열(모르는 열 포함)
        int before = errors.size();
        Set<String> seen = new LinkedHashSet<>();
        if (headerRow != null) {
            for (Map.Entry<Integer, Cell> c : headerRow.cells().entrySet()) {
                String name = headerName(c.getValue().value());
                if (name == null) {
                    continue;
                }
                namedColumns.add(c.getKey());
                if (!seen.add(name)) {
                    errors.add(error(spec, 1, name, "열 이름이 겹칩니다."));
                    continue;
                }
                if (contract.contains(name)) {
                    header.put(c.getKey(), name);
                } else {
                    warnings.add(error(spec, 1, name, "모르는 열이라 무시합니다."));
                }
            }
        }
        for (String column : contract) {
            if (!seen.contains(column)) {
                errors.add(error(spec, 1, column, "필수 열이 없습니다(1행 열 이름)."));
            }
        }
        if (errors.size() > before) {
            return null; // 열 구조가 틀리면 행은 보지 않는다(MasterDataFileReader와 같음)
        }

        List<Map<String, Object>> rows = new ArrayList<>();
        boolean unnamedValue = false;
        for (RawRow r : raw) {
            if (r.rowNo() <= 1) {
                continue;
            }
            Map<String, Object> row = new LinkedHashMap<>();
            contract.forEach(column -> row.put(column, null));
            boolean empty = true;
            List<MasterDataError> cellErrors = new ArrayList<>();
            for (Map.Entry<Integer, Cell> c : r.cells().entrySet()) {
                Cell cell = c.getValue();
                String column = header.get(c.getKey());
                if (cell.error() == null && cell.value() == null) {
                    continue;
                }
                if (column == null) {
                    unnamedValue |= !namedColumns.contains(c.getKey()); // 모르는 열은 1행 경고로 이미 알렸다
                    continue;
                }
                empty = false;
                if (cell.error() != null) {
                    cellErrors.add(error(spec, r.rowNo(), column, cell.error()));
                } else {
                    row.put(column, cell.value());
                }
            }
            if (empty) {
                continue;
            }
            errors.addAll(cellErrors);
            rows.add(Collections.unmodifiableMap(row));
            rowNos.add(r.rowNo());
        }
        if (unnamedValue) {
            warnings.add(error(spec, null, null, "열 이름이 없는 칸의 값은 무시합니다."));
        }
        if (rows.isEmpty()) {
            errors.add(error(spec, null, null, "데이터 행이 없습니다(2행부터)."));
        }
        return new SheetData(spec.file(), spec.sheetName(), contract, rows);
    }

    private static String headerName(Object value) {
        if (value == null) {
            return null;
        }
        String text = value instanceof String s ? s : String.valueOf(value);
        text = text.strip();
        return text.isEmpty() ? null : text;
    }

    private static MasterDataError error(SheetSpec spec, Integer row, String field, String reason) {
        return new MasterDataError(spec.file(), spec.sheetName(), row, null, field, reason);
    }

    // ---------- zip ----------

    private static Map<String, byte[]> unzip(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            throw new MasterDataWorkbookUnreadableException("빈 파일입니다.");
        }
        if (bytes.length < 4 || bytes[0] != 'P' || bytes[1] != 'K' || bytes[2] != 3 || bytes[3] != 4) {
            throw new MasterDataWorkbookUnreadableException(NOT_XLSX);
        }
        Map<String, byte[]> parts = new HashMap<>();
        long total = 0;
        byte[] buffer = new byte[8192];
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(bytes), StandardCharsets.UTF_8)) {
            ZipEntry entry;
            int count = 0;
            while ((entry = zip.getNextEntry()) != null) {
                if (++count > MAX_ENTRIES) {
                    throw new MasterDataWorkbookUnreadableException("압축 안의 파일이 너무 많습니다.");
                }
                if (entry.isDirectory()) {
                    continue;
                }
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                int n;
                while ((n = zip.read(buffer)) > 0) {
                    total += n;
                    if (total > MAX_UNCOMPRESSED_BYTES) {
                        throw new MasterDataWorkbookUnreadableException("압축을 푼 크기가 너무 큽니다(최대 32 MiB).");
                    }
                    out.write(buffer, 0, n);
                }
                parts.putIfAbsent(partName(entry.getName()), out.toByteArray());
            }
        } catch (IOException | IllegalArgumentException e) {
            throw new MasterDataWorkbookUnreadableException(BROKEN);
        }
        if (parts.isEmpty()) {
            throw new MasterDataWorkbookUnreadableException(NOT_XLSX);
        }
        return parts;
    }

    /** OPC 부품 이름은 대소문자를 가리지 않는다. 앞의 '/'를 빼고 소문자로 맞춘다 */
    private static String partName(String name) {
        String n = name.replace('\\', '/');
        while (n.startsWith("/")) {
            n = n.substring(1);
        }
        return n.toLowerCase(Locale.ROOT);
    }

    private record Relationship(String type, String target) {
    }

    /** 압축을 푼 부품들과 관계(.rels) 찾기 */
    private static final class Package {

        private final Map<String, byte[]> parts;

        Package(Map<String, byte[]> parts) {
            this.parts = parts;
        }

        boolean has(String path) {
            return parts.containsKey(partName(path));
        }

        byte[] require(String path) {
            byte[] part = parts.get(partName(path));
            if (part == null) {
                throw new MasterDataWorkbookUnreadableException(NOT_XLSX);
            }
            return part;
        }

        String officeDocument() {
            Map<String, Relationship> rels = relationships("");
            return rels.values().stream()
                    .filter(r -> r.type().endsWith("/officeDocument"))
                    .map(Relationship::target)
                    .findFirst()
                    .orElse("xl/workbook.xml");
        }

        /** 부품 하나의 관계. 키는 Id, target은 패키지 기준 경로로 바꿔 둔다 */
        Map<String, Relationship> relationships(String source) {
            int slash = source.lastIndexOf('/');
            String dir = slash < 0 ? "" : source.substring(0, slash + 1);
            String relsPath = dir + "_rels/" + source.substring(slash + 1) + ".rels";
            Map<String, Relationship> rels = new HashMap<>();
            byte[] xml = parts.get(partName(relsPath));
            if (xml == null) {
                return rels;
            }
            parseXml(xml, r -> {
                if (r.getEventType() == XMLStreamConstants.START_ELEMENT && "Relationship".equals(r.getLocalName())) {
                    String id = r.getAttributeValue(null, "Id");
                    String target = r.getAttributeValue(null, "Target");
                    String type = r.getAttributeValue(null, "Type");
                    if (id != null && target != null && !"External".equals(r.getAttributeValue(null, "TargetMode"))) {
                        rels.put(id, new Relationship(type == null ? "" : type, resolve(dir, target)));
                    }
                }
            });
            return rels;
        }

        java.util.Optional<String> findByType(Map<String, Relationship> rels, String typeSuffix) {
            return rels.values().stream().filter(r -> r.type().endsWith(typeSuffix))
                    .map(Relationship::target).filter(this::has).findFirst();
        }

        private static String resolve(String dir, String target) {
            String path = target.startsWith("/") ? target.substring(1) : dir + target;
            List<String> out = new ArrayList<>();
            for (String seg : path.split("/")) {
                if (seg.equals("..")) {
                    if (!out.isEmpty()) {
                        out.remove(out.size() - 1);
                    }
                } else if (!seg.isEmpty() && !seg.equals(".")) {
                    out.add(seg);
                }
            }
            return String.join("/", out);
        }
    }

    // ---------- 통합 문서·공유 문자열·서식 ----------

    /** @param sheets 시트 이름 → 관계 Id (통합 문서 순서) */
    private record WorkbookInfo(Map<String, String> sheets, boolean date1904) {
    }

    private static WorkbookInfo readWorkbook(byte[] xml) {
        Map<String, String> sheets = new LinkedHashMap<>();
        boolean[] date1904 = {false};
        parseXml(xml, r -> {
            if (r.getEventType() != XMLStreamConstants.START_ELEMENT) {
                return;
            }
            if ("workbookPr".equals(r.getLocalName())) {
                String v = r.getAttributeValue(null, "date1904");
                date1904[0] = "1".equals(v) || "true".equalsIgnoreCase(v);
            } else if ("sheet".equals(r.getLocalName())) {
                String name = r.getAttributeValue(null, "name");
                String id = null;
                for (int i = 0; i < r.getAttributeCount(); i++) {
                    if ("id".equals(r.getAttributeLocalName(i)) && r.getAttributeNamespace(i) != null) {
                        id = r.getAttributeValue(i);
                    }
                }
                if (name != null) {
                    sheets.putIfAbsent(name, id == null ? "" : id);
                }
            }
        });
        return new WorkbookInfo(sheets, date1904[0]);
    }

    /** 공유 문자열 &lt;si&gt;마다 &lt;t&gt;를 이어 붙인다. 윗주(&lt;rPh&gt;)는 뺀다 */
    private static List<String> readSharedStrings(byte[] xml) {
        List<String> strings = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        int[] state = {0, 0, 0}; // inSi, inT, inRPh
        parseXml(xml, r -> {
            switch (r.getEventType()) {
                case XMLStreamConstants.START_ELEMENT -> {
                    switch (r.getLocalName()) {
                        case "si" -> {
                            state[0] = 1;
                            current.setLength(0);
                        }
                        case "t" -> state[1] = 1;
                        case "rPh" -> state[2] = 1;
                        default -> { }
                    }
                }
                case XMLStreamConstants.CHARACTERS, XMLStreamConstants.CDATA, XMLStreamConstants.SPACE -> {
                    if (state[0] == 1 && state[1] == 1 && state[2] == 0) {
                        current.append(r.getText());
                    }
                }
                case XMLStreamConstants.END_ELEMENT -> {
                    switch (r.getLocalName()) {
                        case "si" -> {
                            state[0] = 0;
                            strings.add(current.toString());
                        }
                        case "t" -> state[1] = 0;
                        case "rPh" -> state[2] = 0;
                        default -> { }
                    }
                }
                default -> { }
            }
        });
        return strings;
    }

    /** 셀 서식(cellXfs) 번호 → 날짜·시각 서식인가 */
    private static boolean[] readDateStyles(byte[] xml) {
        Map<Integer, String> customFormats = new HashMap<>();
        List<Integer> cellFormats = new ArrayList<>();
        boolean[] inCellXfs = {false};
        parseXml(xml, r -> {
            if (r.getEventType() == XMLStreamConstants.START_ELEMENT) {
                switch (r.getLocalName()) {
                    case "numFmt" -> {
                        Integer id = integer(r.getAttributeValue(null, "numFmtId"));
                        String code = r.getAttributeValue(null, "formatCode");
                        if (id != null && code != null) {
                            customFormats.put(id, code);
                        }
                    }
                    case "cellXfs" -> inCellXfs[0] = true;
                    case "xf" -> {
                        if (inCellXfs[0]) {
                            Integer id = integer(r.getAttributeValue(null, "numFmtId"));
                            cellFormats.add(id == null ? 0 : id);
                        }
                    }
                    default -> { }
                }
            } else if (r.getEventType() == XMLStreamConstants.END_ELEMENT && "cellXfs".equals(r.getLocalName())) {
                inCellXfs[0] = false;
            }
        });
        boolean[] dates = new boolean[cellFormats.size()];
        for (int i = 0; i < dates.length; i++) {
            int id = cellFormats.get(i);
            String code = customFormats.get(id);
            dates[i] = code != null ? isDateFormat(code) : BUILTIN_DATE_FORMATS.contains(id);
        }
        return dates;
    }

    static boolean isDateFormat(String code) {
        String section = code.split(";", -1)[0];
        String stripped = FORMAT_STRIP.matcher(section).replaceAll("");
        return FORMAT_DATE.matcher(stripped).find();
    }

    private static Integer integer(String text) {
        if (text == null) {
            return null;
        }
        try {
            return Integer.valueOf(text.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    // ---------- 워크시트 ----------

    /** 칸 하나. value는 문자열·Integer·Long·Double·Boolean·null. error가 있으면 쓸 수 없는 칸이다 */
    private record Cell(Object value, String error) {
    }

    /** @param cells 열 번호(0부터) → 칸 */
    private record RawRow(int rowNo, Map<Integer, Cell> cells) {
    }

    private static List<RawRow> readWorksheet(byte[] xml, CellReader cells) {
        List<RawRow> rows = new ArrayList<>();
        WorksheetHandler handler = new WorksheetHandler(cells, rows);
        parseXml(xml, handler::handle);
        return rows;
    }

    private static final class WorksheetHandler {

        private final CellReader cells;
        private final List<RawRow> rows;
        private int lastRow;
        private int lastCol;
        private Map<Integer, Cell> row;
        private int rowNo;
        // 지금 읽는 칸
        private boolean inCell;
        private int col;
        private String type;
        private int style;
        private final StringBuilder value = new StringBuilder();
        private final StringBuilder inline = new StringBuilder();
        private boolean hasValue;
        private boolean inV;
        private boolean inIs;
        private boolean inT;
        private boolean inRPh;

        WorksheetHandler(CellReader cells, List<RawRow> rows) {
            this.cells = cells;
            this.rows = rows;
        }

        void handle(XMLStreamReader r) {
            switch (r.getEventType()) {
                case XMLStreamConstants.START_ELEMENT -> start(r);
                case XMLStreamConstants.CHARACTERS, XMLStreamConstants.CDATA, XMLStreamConstants.SPACE -> {
                    if (inV) {
                        value.append(r.getText());
                    } else if (inIs && inT && !inRPh) {
                        inline.append(r.getText());
                    }
                }
                case XMLStreamConstants.END_ELEMENT -> end(r.getLocalName());
                default -> { }
            }
        }

        private void start(XMLStreamReader r) {
            switch (r.getLocalName()) {
                case "row" -> {
                    Integer n = integer(r.getAttributeValue(null, "r"));
                    rowNo = n != null ? n : lastRow + 1;
                    lastRow = rowNo;
                    lastCol = -1;
                    row = new HashMap<>();
                }
                case "c" -> {
                    if (row == null) {
                        return;
                    }
                    inCell = true;
                    Integer c = columnIndex(r.getAttributeValue(null, "r"));
                    col = c != null ? c : lastCol + 1;
                    lastCol = col;
                    type = r.getAttributeValue(null, "t");
                    Integer s = integer(r.getAttributeValue(null, "s"));
                    style = s == null ? 0 : s;
                    value.setLength(0);
                    inline.setLength(0);
                    hasValue = false;
                }
                case "v" -> {
                    if (inCell) {
                        inV = true;
                        hasValue = true;
                    }
                }
                case "is" -> inIs = inCell;
                case "t" -> inT = inIs;
                case "rPh" -> inRPh = inIs;
                default -> { }
            }
        }

        private void end(String name) {
            switch (name) {
                case "v" -> inV = false;
                case "t" -> inT = false;
                case "rPh" -> inRPh = false;
                case "is" -> inIs = false;
                case "c" -> {
                    if (inCell) {
                        row.put(col, cells.read(type, style, hasValue ? value.toString() : null, inline.toString()));
                        inCell = false;
                    }
                }
                case "row" -> {
                    if (row != null) {
                        rows.add(new RawRow(rowNo, row));
                        row = null;
                    }
                }
                default -> { }
            }
        }
    }

    /** "AB12" → 27 (0부터). 형식이 틀리면 null */
    private static Integer columnIndex(String ref) {
        if (ref == null) {
            return null;
        }
        int n = 0;
        int i = 0;
        while (i < ref.length() && Character.isLetter(ref.charAt(i))) {
            n = n * 26 + (Character.toUpperCase(ref.charAt(i)) - 'A' + 1);
            i++;
        }
        return i == 0 ? null : n - 1;
    }

    /** 칸 종류(t)와 서식(s)으로 값을 만든다 */
    private static final class CellReader {

        private final List<String> sharedStrings;
        private final boolean[] dateStyles;
        private final boolean date1904;

        CellReader(List<String> sharedStrings, boolean[] dateStyles, boolean date1904) {
            this.sharedStrings = sharedStrings;
            this.dateStyles = dateStyles;
            this.date1904 = date1904;
        }

        Cell read(String type, int style, String v, String inline) {
            String t = type == null ? "n" : type;
            return switch (t) {
                case "s" -> {
                    Integer index = integer(v);
                    if (index == null || index < 0 || index >= sharedStrings.size()) {
                        throw new MasterDataWorkbookUnreadableException(BROKEN);
                    }
                    yield new Cell(text(sharedStrings.get(index)), null);
                }
                case "inlineStr" -> new Cell(text(inline), null);
                case "str" -> new Cell(text(v), null);
                case "b" -> new Cell(v == null ? null : "1".equals(v.trim()) || "true".equalsIgnoreCase(v.trim()), null);
                case "e" -> new Cell(null, "수식 오류 값입니다: " + (v == null ? "" : v.trim()));
                case "d" -> new Cell(text(v), null); // ISO 8601 날짜 문자열 그대로
                default -> number(style, v);
            };
        }

        private Cell number(int style, String v) {
            if (v == null || v.isBlank()) {
                return new Cell(null, null);
            }
            BigDecimal n;
            try {
                n = new BigDecimal(v.trim());
            } catch (NumberFormatException e) {
                return new Cell(null, "숫자 칸의 값을 읽을 수 없습니다.");
            }
            if (style >= 0 && style < dateStyles.length && dateStyles[style] && n.signum() >= 0) {
                return new Cell(excelDate(n.doubleValue(), date1904), null);
            }
            return new Cell(cleanNumber(n), null);
        }

        /** xlsx2json clean(): 앞뒤 공백을 지우고, 비면 null */
        private static String text(String s) {
            if (s == null) {
                return null;
            }
            String stripped = s.strip();
            return stripped.isEmpty() ? null : stripped;
        }
    }

    /** xlsx2json clean(): float.is_integer()면 int */
    static Object cleanNumber(BigDecimal n) {
        BigDecimal stripped = n.stripTrailingZeros();
        if (stripped.scale() <= 0) {
            try {
                return stripped.intValueExact();
            } catch (ArithmeticException e) {
                try {
                    return stripped.longValueExact();
                } catch (ArithmeticException tooBig) {
                    return n.doubleValue();
                }
            }
        }
        return n.doubleValue();
    }

    /** openpyxl from_excel() + isoformat(): 1 미만은 시각, 아니면 날짜·시각 */
    static String excelDate(double value, boolean date1904) {
        double day = Math.floor(value);
        long millis = Math.round((value - day) * DAY_MILLIS);
        if (value < 1 && millis < DAY_MILLIS) {
            return iso(LocalTime.ofNanoOfDay(millis * 1_000_000L), TIME);
        }
        LocalDate epoch = date1904 ? MAC_EPOCH : WINDOWS_EPOCH;
        long days = (long) day;
        if (!date1904 && value > 0 && value < 60) {
            days += 1; // 1900-02-29(없는 날) 앞쪽 보정. openpyxl과 같다
        }
        LocalDateTime at = epoch.atStartOfDay().plusDays(days).plusNanos(millis * 1_000_000L);
        return iso(at, DATE_TIME);
    }

    private static String iso(java.time.temporal.TemporalAccessor t, DateTimeFormatter base) {
        String text = base.format(t);
        int nanos = t.get(java.time.temporal.ChronoField.NANO_OF_SECOND);
        return nanos == 0 ? text : text + String.format(Locale.ROOT, ".%06d", nanos / 1000);
    }

    // ---------- XML ----------

    @FunctionalInterface
    private interface XmlHandler {
        void handle(XMLStreamReader reader);
    }

    /** 외부 엔티티·DTD를 끈 StAX로 읽는다(XXE 방지). 형식이 틀리면 손상된 파일로 본다 */
    private static void parseXml(byte[] xml, XmlHandler handler) {
        XMLInputFactory factory = XMLInputFactory.newFactory();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        XMLStreamReader reader = null;
        try {
            reader = factory.createXMLStreamReader(new ByteArrayInputStream(xml));
            while (reader.hasNext()) {
                reader.next();
                handler.handle(reader);
            }
        } catch (XMLStreamException e) {
            throw new MasterDataWorkbookUnreadableException(BROKEN);
        } finally {
            if (reader != null) {
                try {
                    reader.close();
                } catch (XMLStreamException ignored) {
                    // 읽기는 끝났다
                }
            }
        }
    }
}
